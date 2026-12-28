/**
 * 卡顿升级（stall escalation）—— 「短时间多次停下来加载」→ 自动并行缓存 → 仍不行再换源。
 *
 * 与 stallFailover.ts 的分工：
 *   - stallFailover: 单次**长**卡（连续缓冲 ≥12s）→ 按测速挑「显著更快」的源换源；
 *   - 本模块: 慢源「还能播但一直抖」时的升级阶梯 —— 播几秒停一下、反复出现，单次都不到
 *     12s 阈值，看门狗永远不触发，用户只能干等。
 *
 * 阶梯（2026-12-28 用户要求）：
 *   1) 滑动窗口（STALL_WINDOW_MS）内卡顿起始次数达 STALL_COUNT_FOR_BOOST
 *      → 自动开启并行缓存（预取路数至少抬到 AUTO_BOOST_LANES；用户档位更高则不动）；
 *   2) 并行缓存生效后的观察期（BOOST_GRACE_MS）内**不换源** —— 刚开就被切走等于白试；
 *   3) 观察期过后仍卡 → 交回原有「看门狗换源」逻辑（pickStallTarget → changeSource）；
 *   4) 距上次卡顿已满 BOOST_IDLE_MS → 退出并行缓存，回到用户档位。
 *
 * 纯状态对象 + 纯函数：不读 window、不读时钟 —— 时间由调用方传入（可单测）。
 */

/** 「短时间」的统计窗口（ms） */
export const STALL_WINDOW_MS = 60_000
/** 窗口内卡顿起始次数达到该值 → 自动开启并行缓存 */
export const STALL_COUNT_FOR_BOOST = 3
/** 自动并行缓存的最少预取路数（用户档位更高时用用户的；不降档） */
export const AUTO_BOOST_LANES = 2
/** 并行缓存观察期：期内不换源，给并行补缓冲留机会 */
export const BOOST_GRACE_MS = 60_000
/** 距上次卡顿满这么久 → 退出并行缓存（回到用户档位） */
export const BOOST_IDLE_MS = 180_000

export interface EscalationState {
  /** 滑动窗口内的卡顿起始时刻（ms） */
  onsets: number[]
  /** 本次并行缓存的起始时刻；null = 未开启 */
  boostedAt: number | null
  /** 最近一次卡顿起始时刻；0 = 还没有过 */
  lastOnsetAt: number
}

/** 初始状态 */
export function createEscalation(): EscalationState {
  return { onsets: [], boostedAt: null, lastOnsetAt: 0 }
}

/** 记录一次卡顿起始（按窗口裁剪旧记录）；返回新状态（不原地改，便于测试断言） */
export function noteStallOnset(s: EscalationState, now: number): EscalationState {
  const cut = now - STALL_WINDOW_MS
  const onsets = s.onsets.filter((t) => t > cut)
  onsets.push(now)
  return { ...s, onsets, lastOnsetAt: now }
}

/** 窗口内次数已达门槛且尚未开启并行缓存 → 应升级 */
export function shouldStartBoost(s: EscalationState): boolean {
  return s.boostedAt === null && s.onsets.length >= STALL_COUNT_FOR_BOOST
}

/** 开启并行缓存（记生效时刻） */
export function startBoost(s: EscalationState, now: number): EscalationState {
  return { ...s, boostedAt: now }
}

/** 并行缓存是否仍在生效 */
export function isBoosted(s: EscalationState): boolean {
  return s.boostedAt !== null
}

/** 并行缓存观察期还剩多久（ms）；不在观察期内返回 0。
 *  给「观察期内被挡下的换源评估」按剩余时间重排一次复查用 —— 长卡期间 buffering 不会
 *  再翻 false→true（watch 不会再触发），只 return 不重排就再也走不到换源评估。 */
export function boostGraceRemainingMs(s: EscalationState, now: number): number {
  if (s.boostedAt === null) return 0
  const left = BOOST_GRACE_MS - (now - s.boostedAt)
  return left > 0 ? left : 0
}

/** 并行缓存观察期内（距开启不足 BOOST_GRACE_MS）→ 先不换源 */
export function boostDeferringFailover(s: EscalationState, now: number): boolean {
  return boostGraceRemainingMs(s, now) > 0
}

/** 并行缓存空闲退出：距上次卡顿已满 BOOST_IDLE_MS */
export function boostIdleExpired(s: EscalationState, now: number): boolean {
  return s.boostedAt !== null && s.lastOnsetAt > 0 && now - s.lastOnsetAt >= BOOST_IDLE_MS
}

/** 结束并行缓存（回到用户档位）；窗口一并清空，避免退出后立刻又被旧记录升级 */
export function stopBoost(): EscalationState {
  return createEscalation()
}

/**
 * 生效预取路数：并行缓存期 = 至少 AUTO_BOOST_LANES 路；否则就是用户档位路数。
 * 只抬不降 —— 用户本来就选了更高档位（如极致 4 路）时不受影响。
 */
export function lanesWithBoost(tierLanes: number, boosted: boolean): number {
  return boosted ? Math.max(tierLanes, AUTO_BOOST_LANES) : tierLanes
}
