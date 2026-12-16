import { afterEach, describe, expect, it, vi } from 'vitest'
import { createSegmentPrefetcher } from './segmentPrefetch'

/**
 * 预取的三个关键契约（2026-11-25 线上问题回归）：
 *  1. 锚点 = **hls 正在加载的分片**，预取它后面的 N 个（不能锚在"正在播放"，否则全打在已缓冲区间）；
 *  2. 自检口径（2026-12-11 加严）：`no-store` 禁用；`no-cache` **且无 ETag/Last-Modified** 也禁用
 *     （没有校验器时 hls 会重新下完整个 body，预取等于白下 ⇒ 比不开还慢）；
 *  3. 连续加载不重复预取同一个后续分片（水位 prefetchedUpTo）。
 */

const frags = (n: number): { url: string }[] =>
  Array.from({ length: n }, (_, i) => ({ url: `https://cdn.test/s${i}.ts` }))
const url = (i: number): string => `https://cdn.test/s${i}.ts`

function resp(cacheControl: string, etag: string | null = '"v1"'): Response {
  return {
    status: 200,
    ok: true,
    headers: {
      get: (k: string) => {
        const n = k.toLowerCase()
        if (n === 'cache-control') return cacheControl
        if (n === 'etag') return etag
        if (n === 'last-modified') return null
        return null
      }
    },
    arrayBuffer: async () => new ArrayBuffer(0)
  } as unknown as Response
}

/** 让已 resolve 的 promise 链跑完 */
const tick = (): Promise<void> => new Promise((r) => setTimeout(r, 0))

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('segmentPrefetch', () => {
  it('从正在加载的分片往后第 6 片开始取（前 5 片留给 hls）', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (u: string) => {
        calls.push(u)
        return resp('no-cache')
      })
    )
    const p = createSegmentPrefetcher({ ahead: 2, maxInflight: 3 })
    p.onLevel(frags(20))
    p.onLoading(3)

    await tick()
    // SKIP_START=6 ⇒ 3+6、3+7
    expect(calls).toEqual([url(9), url(10)])
    expect(p.active).toBe(true)
    p.destroy()
  })

  it('连续加载不重复预取同一分片（水位生效）', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (u: string) => {
        calls.push(u)
        return resp('no-cache')
      })
    )
    const p = createSegmentPrefetcher({ ahead: 2, maxInflight: 3 })
    p.onLevel(frags(20))
    p.onLoading(3)
    await tick()
    calls.length = 0

    p.onLoading(4) // s10 已发起过 ⇒ 只补 s11
    await tick()
    expect(calls).toEqual([url(11)])
    p.destroy()
  })

  it('no-store 才禁用；禁用后不再发请求', async () => {
    let calls = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        calls += 1
        return resp('no-store')
      })
    )
    const p = createSegmentPrefetcher({ ahead: 2 })
    p.onLevel(frags(20))
    p.onLoading(0)
    await tick()

    expect(p.active).toBe(false)
    const before = calls
    p.onLoading(1)
    await tick()
    expect(calls).toBe(before)
    p.destroy()
  })

  it('跳转（seek）会取消在途预取', async () => {
    const signals: AbortSignal[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn((_u: string, init?: RequestInit) => {
        if (init?.signal) signals.push(init.signal)
        return new Promise<Response>(() => {}) // 永不完成，模拟在途
      })
    )
    const p = createSegmentPrefetcher({ ahead: 2 })
    p.onLevel(frags(200))
    p.onLoading(0)
    await Promise.resolve()
    expect(signals.length).toBeGreaterThan(0)

    const before = signals.length
    p.onLoading(100) // 远跳 ⇒ 取消旧区间在途请求（随后会给新区间发新的）
    expect(signals.slice(0, before).every((s) => s.aborted)).toBe(true)
    p.destroy()
  })


  it('并发上限挡住的分片不会被水位吞掉（下轮补上）', async () => {
    const calls: string[] = []
    let release: (() => void) | null = null
    vi.stubGlobal(
      'fetch',
      vi.fn((u: string) => {
        calls.push(u)
        return new Promise<Response>((resolve) => {
          release = () => resolve(resp('no-cache'))
        })
      })
    )
    const p = createSegmentPrefetcher({ ahead: 4, maxInflight: 1 })
    p.onLevel(frags(20))
    p.onLoading(0)
    await Promise.resolve()
    expect(calls).toEqual([url(6)]) // 只发出 1 个（从 +6 起）

    release?.()
    await tick()
    p.onLoading(1)
    await tick()
    // s7 必须在下一轮补上，而不是因为水位被跳过
    expect(calls).toContain(url(7))
    p.destroy()
  })

  it('关掉再开（setAhead 0→2）能重新预取', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (u: string) => {
        calls.push(u)
        return resp('no-cache')
      })
    )
    const p = createSegmentPrefetcher({ ahead: 2 })
    p.onLevel(frags(20))
    p.onLoading(3)
    await tick()

    p.setAhead(0)
    expect(p.active).toBe(false)
    calls.length = 0

    p.setAhead(2) // 水位应被重置，重新按当前位置补
    await tick()
    expect(calls.length).toBeGreaterThan(0)
    p.destroy()
  })

  it('往回 seek 也会重置水位（幅度很小时同样生效）', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (u: string) => {
        calls.push(u)
        return resp('no-cache')
      })
    )
    const p = createSegmentPrefetcher({ ahead: 2 })
    p.onLevel(frags(20))
    p.onLoading(8)
    await tick()
    calls.length = 0

    p.onLoading(6) // 往回 2（小于跳变阈值）
    await tick()
    expect(calls).toEqual([url(12), url(13)])
    p.destroy()
  })

  it('setAhead(0) 关闭并发（清空在途）', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn((_u: string, init?: RequestInit) => {
        void init
        return new Promise<Response>(() => {})
      })
    )
    const p = createSegmentPrefetcher({ ahead: 2 })
    p.onLevel(frags(10))
    p.onLoading(0)
    await Promise.resolve()
    expect(p.active).toBe(true)

    p.setAhead(0)
    expect(p.active).toBe(false)
    p.destroy()
  })
  it('no-cache 但没有 ETag/Last-Modified ⇒ 禁用（预取会被 hls 重新下完，纯浪费）', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => resp('no-cache', null))
    )
    const p = createSegmentPrefetcher({ ahead: 2 })
    p.onLevel(frags(20))
    p.onLoading(0)
    await tick()
    expect(p.active).toBe(false)
    p.destroy()
  })

  it('startIdx 后越界 ⇒ 不发请求（片段不够时不预取）', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (u: string) => {
        calls.push(u)
        return resp('no-cache')
      })
    )
    const p = createSegmentPrefetcher({ ahead: 2 })
    p.onLevel(frags(6)) // 只有 6 片，+6 已经越界
    p.onLoading(0)
    await tick()
    expect(calls).toEqual([])
    p.destroy()
  })

  it('setPaused(true) 期间不发起预取，恢复后按水位补上', async () => {
    const calls: string[] = []
    let release: (() => void) | null = null
    vi.stubGlobal(
      'fetch',
      vi.fn((u: string) => {
        calls.push(u)
        return new Promise<Response>((resolve) => {
          release = () => resolve(resp('no-cache'))
        })
      })
    )
    const p = createSegmentPrefetcher({ ahead: 2, maxInflight: 1 })
    p.onLevel(frags(20))
    p.setPaused(true) // 进缓冲：不应该发任何请求
    p.onLoading(0)
    await tick()
    expect(calls).toEqual([])

    p.setPaused(false) // 恢复播放：补上从 +6 起的第一个
    await tick()
    expect(calls).toEqual([url(6)])
    release?.()
    await tick()
    p.destroy()
  })

  it('setPaused 幂等：重复设同一值不重复触发', async () => {
    const calls: string[] = []
    vi.stubGlobal('fetch', vi.fn(async (u: string) => { calls.push(u); return resp('no-cache') }))
    const p = createSegmentPrefetcher({ ahead: 2 })
    p.onLevel(frags(10))
    p.setPaused(true)
    p.setPaused(true)
    p.onLoading(0)
    await tick()
    expect(calls).toEqual([])
    p.destroy()
  })

  // ==================== 2026-12-15 批次：304 跳窗 / 并发档位 / 指标 ====================

  /** 构造一个返回 304 的 Response（无 body） */
  function resp304(): Response {
    return {
      status: 304,
      ok: false,
      headers: { get: () => null },
      arrayBuffer: async () => {
        throw new Error('304 不应调用 arrayBuffer')
      }
    } as unknown as Response
  }

  it('304 不调 arrayBuffer（否则白分配 1MB）', async () => {
    let abCalls = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        return {
          status: 304,
          ok: false,
          headers: { get: () => null },
          arrayBuffer: async () => {
            abCalls += 1
            return new ArrayBuffer(0)
          }
        } as unknown as Response
      })
    )
    const p = createSegmentPrefetcher({ ahead: 4 })
    p.onLevel(frags(20))
    p.onLoading(0)
    await tick()
    expect(abCalls).toBe(0)
    expect(p.getStats().cached).toBeGreaterThan(0)
    p.destroy()
  })

  it('304 后指数退避跳窗：步长 3→6→12 翻倍', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (u: string) => {
        calls.push(u)
        return resp304()
      })
    )
    const p = createSegmentPrefetcher({ ahead: 12, maxInflight: 1 })
    p.onLevel(frags(60))
    p.onLoading(0)
    await tick()

    // 起点 6；每次返回 304 就翻倍后退，**跳完从新位置继续探**（不再受窗口边界束缚）：
    //   s6 304 ⇒ skipUntil=9,  step=6
    //   s9 304 ⇒ skipUntil=15, step=12
    //   s15 304 ⇒ skipUntil=27, step=24
    //   s27 304 ⇒ skipUntil=51, step=48（封顶）
    //   s51 304 ⇒ skipUntil=99，但片段只有 60 片 ⇒ 停
    expect(calls).toEqual([url(6), url(9), url(15), url(27), url(51)])
    p.destroy()
  })

  it('已知 304 的 URL 不再重复请求', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (u: string) => {
        calls.push(u)
        return resp304()
      })
    )
    const p = createSegmentPrefetcher({ ahead: 4, maxInflight: 1 })
    p.onLevel(frags(40))
    p.onLoading(0)
    await tick()
    const first = [...calls]
    calls.length = 0
    // 同一位置再触发：已缓存的 URL 直接跳过，不再发请求
    p.onLoading(0)
    await tick()
    expect(calls).toEqual([])
    expect(first.length).toBeGreaterThan(0)
    p.destroy()
  })

  it('200 计入 hit 并记录可复用下标，hls 取用时计 consumed', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => resp('no-cache')))
    const p = createSegmentPrefetcher({ ahead: 2, maxInflight: 2 })
    p.onLevel(frags(20))
    p.onLoading(0)
    await tick()
    const st = p.getStats()
    expect(st.hit).toBe(2) // s6, s7 都是 200
    expect(st.cached).toBe(0)
    // hls 随后取 s6 ⇒ 命中预取
    p.onLoading(6)
    await tick()
    expect(p.getStats().consumed).toBe(1)
    p.destroy()
  })

  it('maxInflight 可运行时调整（档位切换），调大后立刻补位', async () => {
    const calls: string[] = []
    let release: (() => void) | null = null
    vi.stubGlobal(
      'fetch',
      vi.fn((u: string) => {
        calls.push(u)
        return new Promise<Response>((resolve) => {
          release = () => resolve(resp('no-cache'))
        })
      })
    )
    const p = createSegmentPrefetcher({ ahead: 4, maxInflight: 1 })
    p.onLevel(frags(20))
    p.onLoading(0)
    await Promise.resolve()
    expect(calls).toEqual([url(6)]) // 并发 1 ⇒ 只发 1 个（从 +6 起）

    p.setMaxInflight(3)
    await Promise.resolve()
    expect(calls.length).toBe(3) // 立刻补到 3 路
    expect(p.getStats().maxInflight).toBe(3)
    release?.()
    p.destroy()
  })

  it('连续 304 不会暂停预取（用退避代替暂停，seek 回看不误判）', async () => {
    // 2026-12-15 用户定：不做「连续 N 次 304 就暂停」——用户 seek 回去看时
    // 那一段本来就在缓存里，一暂停就把后续预取误杀了。改为指数退避跳窗。
    let calls = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        calls += 1
        return resp304()
      })
    )
    const p = createSegmentPrefetcher({ ahead: 12, maxInflight: 1 })
    p.onLevel(frags(400))
    for (let i = 0; i < 8; i += 1) {
      p.onLoading(i)
      await tick()
    }
    // 历经多次连续 304 也不暂停
    expect(p.getStats().paused).toBe(false)
    expect(p.getStats().cached).toBeGreaterThan(0)
    p.destroy()
  })

  it('换 level 清空 304 记忆与指标分母不受影响', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (u: string) => {
        calls.push(u)
        return resp304()
      })
    )
    const p = createSegmentPrefetcher({ ahead: 4, maxInflight: 1 })
    p.onLevel(frags(40))
    p.onLoading(0)
    await tick()
    // 304 后仍会继续往前探（skipUntil 推进），故计数 >= 1 而非恰好 1
    expect(p.getStats().cached).toBeGreaterThanOrEqual(1)

    calls.length = 0
    p.onLevel(frags(40)) // 换 level（URL 相同但语义上作废）
    await tick()
    // 清空 cachedUrls 后，同一片应可再次发起探测
    expect(calls.length).toBeGreaterThan(0)
    p.destroy()
  })

  it('wasteRate / hitRate 计算正确', async () => {
    let n = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        n += 1
        return n <= 2 ? resp('no-cache') : resp304()
      })
    )
    const p = createSegmentPrefetcher({ ahead: 4, maxInflight: 1 })
    p.onLevel(frags(40))
    p.onLoading(0)
    await tick()
    p.onLoading(3)
    await tick()
    const st = p.getStats()
    expect(st.issued).toBeGreaterThanOrEqual(3)
    expect(st.wasteRate).toBeCloseTo(st.cached / st.issued, 5)
    p.destroy()
  })

  // ==================== 2026-12-15 下半场：路数 × 60s 动态深度 ====================

  it('传 secondsPerLane 后，深度由「路数×60s÷分片时长」算出（不再看 ahead）', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (u: string) => {
        calls.push(u)
        return resp('no-cache')
      })
    )
    // 分片时长 5s；2 路 → 120s ÷ 5s = 24 片窗口
    const withDur = (n: number): { url: string; duration: number }[] =>
      Array.from({ length: n }, (_, i) => ({ url: `https://cdn.test/s${i}.ts`, duration: 5 }))
    const p = createSegmentPrefetcher({
      ahead: 0, // 保底值：有 duration 时不用它
      maxInflight: 2,
      secondsPerLane: 60
    })
    p.onLevel(withDur(80))
    p.onLoading(0)
    await tick()
    expect(p.getStats().ahead).toBe(24)
    // 不打断言 calls.length：resp 立即 resolve 时 finally 会马上补位，
    // 最终会把 24 片窗口全发完（并发上限只是瞬时闸门，不是总量限制）。
    p.destroy()
  })

  it('4 路 ⇒ 240s 窗口（比 2 路的 120s 铺得更远）', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => resp('no-cache')))
    const withDur = (n: number): { url: string; duration: number }[] =>
      Array.from({ length: n }, (_, i) => ({ url: `https://cdn.test/s${i}.ts`, duration: 5 }))
    const p = createSegmentPrefetcher({ ahead: 0, maxInflight: 4, secondsPerLane: 60 })
    p.onLevel(withDur(200))
    p.onLoading(0)
    await tick()
    expect(p.getStats().ahead).toBe(48) // 240 / 5
    p.destroy()
  })

  it('无 duration 信息时按「每路 12 片」兜底（不静默关闭）', async () => {
    // 2026-12-15 审查修正：原实现退回 `aheadBase`，而 usePlayer 传的是 ahead:0 ⇒
    // 拿不到 duration 时预取会**静默死掉**，且无任何信号可发现。
    vi.stubGlobal('fetch', vi.fn(async () => resp('no-cache')))
    const p = createSegmentPrefetcher({ ahead: 4, maxInflight: 2, secondsPerLane: 60 })
    p.onLevel(frags(40)) // 无 duration
    p.onLoading(0)
    await tick()
    expect(p.getStats().ahead).toBe(24) // 2 路 × 12 片
    p.destroy()
  })

  it('无 duration 且调用方传 ahead:0 ⇒ 仍会预取（不会静默关闭）', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (u: string) => {
        calls.push(u)
        return resp('no-cache')
      })
    )
    const p = createSegmentPrefetcher({ ahead: 0, maxInflight: 1, secondsPerLane: 60 })
    p.onLevel(frags(40))
    p.onLoading(0)
    await tick()
    expect(p.active).toBe(true)
    expect(calls.length).toBeGreaterThan(0)
    p.destroy()
  })

  it('路数=0 ⇒ 不预取（省流/标准档）', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (u: string) => {
        calls.push(u)
        return resp('no-cache')
      })
    )
    const p = createSegmentPrefetcher({ ahead: 0, maxInflight: 0, secondsPerLane: 60 })
    p.onLevel(frags(40))
    p.onLoading(0)
    await tick()
    expect(calls).toEqual([])
    expect(p.getStats().ahead).toBe(0)
    p.destroy()
  })

  it('多路并发不取重：同一片只发起一次', async () => {
    const calls: string[] = []
    const seen = new Map<string, number>()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (u: string) => {
        calls.push(u)
        seen.set(u, (seen.get(u) ?? 0) + 1)
        return resp('no-cache')
      })
    )
    const p = createSegmentPrefetcher({ ahead: 12, maxInflight: 4 })
    p.onLevel(frags(60))
    p.onLoading(0)
    await tick()
    // 推进几轮，可能重进同一窗口
    p.onLoading(1)
    await tick()
    p.onLoading(2)
    await tick()
    // 每个 URL 最多发起一次
    for (const [u, n] of seen) {
      expect(n, `${u} 被重复发起 ${n} 次`).toBe(1)
    }
    expect(calls.length).toBeGreaterThan(0)
    p.destroy()
  })

  // ==================== 2026-12-15：状态在「推进 / seek」下的行为矩阵 ====================
  //
  // 用户问：「seek 后，退避应该重置？参数都要判断是否随播放进度和 seek 变化」
  // 下表把每个状态的行为固化下来：
  //
  //   状态                正常推进(+1)        seek(非 +1)          换 level
  //   skipUntil             保留             重置 -1               重置
  //   skipStep             保留(200 时复位)  重置 3                重置
  //   startedIdx             保留             保留（位置无关）        清空（URL 变了）
  //   cachedUrls            保留             保留（URL 级事实）      清空
  //   ahead                  不变             不变                重算（分片时长可能变）
  //   maxInflight            不变             不变                 不变

  it('深度随播放进度前进：窗口跟着 playing 滑动', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (u: string) => {
        calls.push(u)
        return resp('no-cache')
      })
    )
    const p = createSegmentPrefetcher({ ahead: 4, maxInflight: 1 })
    p.onLevel(frags(80))
    p.onLoading(0)
    await tick()
    // 起点 6；resp 立即 resolve 时 finally 会马上补位，所以会取满窗口 s6~s9
    expect(calls).toContain(url(6))
    const firstBatch = [...calls]

    calls.length = 0
    p.onLoading(1) // 正常推进 ⇒ 窗口滑到 [7,11)
    await tick()
    // 关键：新片 s10 进入窗口（旧批次只到 s9）⇒ 证明窗口跟着 playing 前进了
    expect(calls).toContain(url(10))
    expect(firstBatch).not.toContain(url(10))
    p.destroy()
  })

  it('seek 重置退避步长与跳窗水位（旧位置结论不约束新位置）', async () => {
    const seq: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (u: string) => {
        seq.push(u)
        // 6 号一律 304（制造退避），其余 200
        return u.includes('/s6.') ? resp304() : resp('no-cache')
      })
    )
    const p = createSegmentPrefetcher({ ahead: 4, maxInflight: 1 })
    p.onLevel(frags(200))
    p.onLoading(0)
    await tick()
    // s6 → 304 ⇒ 退避已生效（步长 3→6，skipUntil=9）
    expect(seq).toContain(url(6))

    seq.length = 0
    p.onLoading(100) // 大幅 seek
    await tick()
    // seek 后 skipUntil 重置 ⇒ 新窗口 [106,110) 能正常取，不被旧的 9 压住
    expect(seq.length).toBeGreaterThan(0)
    // 且取的是新位置附近的片
    expect(seq).toContain(url(106))
    p.destroy()
  })

  it('小幅前跳也算 seek：旧 skipUntil 不得压住新窗口', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (u: string) => {
        calls.push(u)
        return resp304() // 全 304 ⇒ 退避会把 skipUntil 推到很远
      })
    )
    const p = createSegmentPrefetcher({ ahead: 4, maxInflight: 1 })
    p.onLevel(frags(400))
    p.onLoading(100) // 在 100 附近连续 304 ⇒ skipUntil 被推到 150+
    await tick()
    expect(calls.length).toBeGreaterThan(1) // 确实发生了多次跳窗
    const farSkip = calls.length
    expect(farSkip).toBeGreaterThan(2)

    calls.length = 0
    p.onLoading(105) // 只前跳 5 片（旧判据 ahead+SKIP_START+1=11 不会触发重置）
    await tick()
    // 新窗口 [111,115)。若旧 skipUntil(150+) 仍在 ⇒ 全被跳过。
    // 正确行为：视为 seek ⇒ 重置 ⇒ 从 111 重新探测。
    expect(calls).toContain(url(111))
    p.destroy()
  })

  it('seek 时保留 cachedUrls：回旧位置不重新探测 304 区', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (u: string) => {
        calls.push(u)
        return resp304()
      })
    )
    const p = createSegmentPrefetcher({ ahead: 4, maxInflight: 1 })
    p.onLevel(frags(200))
    p.onLoading(0)
    await tick()
    const probed = [...calls]
    expect(probed.length).toBeGreaterThan(0)

    calls.length = 0
    p.onLoading(50) // seek 走开
    await tick()
    calls.length = 0
    p.onLoading(0) // seek 回原位
    await tick()
    // 回原位时，已探测过的 URL 不应再请求（cachedUrls 保留了）
    for (const u of calls) {
      expect(probed, `${u} 被重复探测了`).not.toContain(u)
    }
    p.destroy()
  })

  it('被 abort 的片允许重取（不因 startedIdx 残留而永久漏取）', async () => {
    const calls: string[] = []
    let release: Array<() => void> = []
    vi.stubGlobal(
      'fetch',
      vi.fn((u: string, init?: RequestInit) => {
        calls.push(u)
        return new Promise<Response>((resolve, reject) => {
          release.push(() => resolve(resp('no-cache')))
          init?.signal?.addEventListener('abort', () => {
            const e = new Error('aborted')
            e.name = 'AbortError'
            reject(e)
          })
        })
      })
    )
    const p = createSegmentPrefetcher({ ahead: 4, maxInflight: 1 })
    p.onLevel(frags(200))
    p.onLoading(0)
    await Promise.resolve()
    const first = [...calls]
    expect(first.length).toBeGreaterThan(0)

    calls.length = 0
    p.onLoading(100) // seek ⇒ abort 在途
    await tick() // 等 abort 的 finally 跑完（减 inflight）
    calls.length = 0
    p.onLoading(0) // 回原位
    await tick()
    // 之前被 abort 的 **s6 本身**必须能重新发起 —— 只断言 calls.length>0 太松：
    // 窗口里 s7/s8/s9 也会被取，漏掉 s6 也照样通过。所以精确断言 s6。
    expect(calls).toContain(url(6))
    p.destroy()
  })

  // ==================== 2026-12-15 审查修正 ====================

  it('seek 取消在途请求不计入 failed（否则指标永远偏高）', async () => {
    // 原实现 catch 里无条件 failed += 1：每次 seek / trim / destroy 的主动 abort
    // 都被算成“失败” ⇒ failed 虚高，指标失去诊断价值。
    vi.stubGlobal(
      'fetch',
      vi.fn(
        (_u: string, init?: { signal?: AbortSignal }) =>
          new Promise<Response>((_res, rej) => {
            init?.signal?.addEventListener('abort', () => {
              const e = new Error('aborted')
              e.name = 'AbortError'
              rej(e)
            })
          })
      )
    )
    const p = createSegmentPrefetcher({ ahead: 4, maxInflight: 1 })
    p.onLevel(frags(80))
    p.onLoading(0)
    await Promise.resolve()
    expect(p.getStats().issued).toBe(1)

    p.onLoading(40) // 大幅跳转 ⇒ abort 在途
    await tick()
    expect(p.getStats().failed).toBe(0) // 关键：主动取消不算失败
    p.destroy()
  })

  it('真网络错计入 failed', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        throw new TypeError('network down')
      })
    )
    const p = createSegmentPrefetcher({ ahead: 4, maxInflight: 1 })
    p.onLevel(frags(40))
    p.onLoading(0)
    await tick()
    expect(p.getStats().failed).toBeGreaterThan(0)
    p.destroy()
  })
})

