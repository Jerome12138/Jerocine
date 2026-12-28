import { describe, it, expect } from 'vitest'
import {
  createEscalation,
  noteStallOnset,
  shouldStartBoost,
  startBoost,
  isBoosted,
  boostDeferringFailover,
  boostGraceRemainingMs,
  boostIdleExpired,
  stopBoost,
  lanesWithBoost,
  STALL_WINDOW_MS,
  STALL_COUNT_FOR_BOOST,
  AUTO_BOOST_LANES,
  BOOST_GRACE_MS,
  BOOST_IDLE_MS
} from './stallEscalation'

/** 连续记 N 次卡顿（每次间隔 gapMs），返回最终状态 */
function boostAfter(times: number, gapMs = 1000) {
  let s = createEscalation()
  let now = 10_000
  for (let i = 0; i < times; i++) {
    s = noteStallOnset(s, now)
    now += gapMs
  }
  return { s, now }
}

describe('stallEscalation —— 短时间多次卡顿 → 自动并行缓冲', () => {
  it('1~2 次卡顿不升级；达 STALL_COUNT_FOR_BOOST 次才提示升级', () => {
    expect(STALL_COUNT_FOR_BOOST).toBeGreaterThanOrEqual(2)
    for (let n = 1; n < STALL_COUNT_FOR_BOOST; n++) {
      expect(shouldStartBoost(boostAfter(n).s)).toBe(false)
    }
    expect(shouldStartBoost(boostAfter(STALL_COUNT_FOR_BOOST).s)).toBe(true)
  })

  it('窗口外的旧卡顿不算数（滚动窗口裁剪）', () => {
    let s = createEscalation()
    s = noteStallOnset(s, 0)
    s = noteStallOnset(s, 1_000)
    s = noteStallOnset(s, 2_000)
    // 越过窗口后再来一次 —— 前三次全过期，窗口内只剩 1 次
    const later = STALL_WINDOW_MS + 3_000
    s = noteStallOnset(s, later)
    expect(s.onsets).toHaveLength(1)
    expect(shouldStartBoost(s)).toBe(false)
  })

  it('已经开始并行缓冲后不再重复提示升级', () => {
    const { s, now } = boostAfter(STALL_COUNT_FOR_BOOST)
    const boosted = startBoost(s, now)
    expect(isBoosted(boosted)).toBe(true)
    expect(shouldStartBoost(boosted)).toBe(false)
    // 连续再加卡顿也不该「再升一次」
    expect(shouldStartBoost(noteStallOnset(boosted, now + 500))).toBe(false)
  })
})

describe('stallEscalation —— 观察期 / 退出', () => {
  it('观察期内不换源；满 BOOST_GRACE_MS 后才放行原换源逻辑', () => {
    const { s, now } = boostAfter(STALL_COUNT_FOR_BOOST)
    const boosted = startBoost(s, now)
    expect(BOOST_GRACE_MS).toBeGreaterThan(0)
    expect(boostDeferringFailover(boosted, now + 100)).toBe(true)
    expect(boostDeferringFailover(boosted, now + BOOST_GRACE_MS - 1)).toBe(true)
    expect(boostDeferringFailover(boosted, now + BOOST_GRACE_MS)).toBe(false)
  })

  it('未开启并行缓冲时从不延迟换源', () => {
    expect(boostDeferringFailover(createEscalation(), 999_999)).toBe(false)
  })

  it('boostGraceRemainingMs: 观察期剩余时间（被挡下的换源评估按它重排复查）', () => {
    const { s, now } = boostAfter(STALL_COUNT_FOR_BOOST)
    const boosted = startBoost(s, now)
    expect(boostGraceRemainingMs(boosted, now)).toBe(BOOST_GRACE_MS)
    expect(boostGraceRemainingMs(boosted, now + 12_000)).toBe(BOOST_GRACE_MS - 12_000)
    // 观察期已过 → 0（不再重排，正常走换源评估）
    expect(boostGraceRemainingMs(boosted, now + BOOST_GRACE_MS)).toBe(0)
    expect(boostGraceRemainingMs(boosted, now + BOOST_GRACE_MS + 5_000)).toBe(0)
    // 未开启 → 0
    expect(boostGraceRemainingMs(createEscalation(), now)).toBe(0)
  })

  it('距上次卡顿满 BOOST_IDLE_MS 才空闲退出', () => {
    const { s, now } = boostAfter(STALL_COUNT_FOR_BOOST)
    const boosted = startBoost(s, now)
    // now 比最后一次卡顿大一个 gap，故按 lastOnsetAt 算
    const last = boosted.lastOnsetAt
    expect(boostIdleExpired(boosted, last + BOOST_IDLE_MS - 1)).toBe(false)
    expect(boostIdleExpired(boosted, last + BOOST_IDLE_MS)).toBe(true)
    // 期间又卡了一次 → 重新计时
    const again = noteStallOnset(boosted, last + BOOST_IDLE_MS - 1)
    expect(boostIdleExpired(again, last + BOOST_IDLE_MS + 100)).toBe(false)
  })

  it('未开启时不会「空闲退出」；stopBoost 把状态整个归零（窗口清空，不立刻再升级）', () => {
    const fresh = createEscalation()
    expect(boostIdleExpired(fresh, 10 ** 9)).toBe(false)
    const { s, now } = boostAfter(STALL_COUNT_FOR_BOOST)
    const stopped = stopBoost()
    expect(isBoosted(stopped)).toBe(false)
    expect(stopped.onsets).toEqual([])
    expect(shouldStartBoost(stopped)).toBe(false)
    // 参数无关性：stopBoost 不需要观察期信息
    expect(boostDeferringFailover(stopped, now)).toBe(false)
    expect(s.boostedAt).toBeNull() // 原状态未被修改
  })
})

describe('stallEscalation —— 并行缓冲的路数', () => {
  it('开启时至少抬到 AUTO_BOOST_LANES 路；关闭时原样返回', () => {
    expect(AUTO_BOOST_LANES).toBe(2)
    expect(lanesWithBoost(1, true)).toBe(2) // 默认「标准」1 路 → 抬到 2 路
    expect(lanesWithBoost(0, true)).toBe(2) // 「省流」不预取 → 抬到 2 路
    expect(lanesWithBoost(1, false)).toBe(1)
    expect(lanesWithBoost(0, false)).toBe(0)
  })

  it('只抬不降：用户本来就选了更高档位（2 路 / 4 路）时不受影响', () => {
    expect(lanesWithBoost(2, true)).toBe(2)
    expect(lanesWithBoost(4, true)).toBe(4)
  })
})
