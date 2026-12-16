/**
 * HLS 分片并发预取（"预热 + 在途合并"方案）· 2026-11-25
 *
 * 背景：hls.js 的分片加载天生是**顺序**的（同一时刻只跑一个分片请求），遇到高 RTT / 限速
 * 就会"拉一段、停一下"。hls.js 1.7.4 提供 `fLoader` 可替换分片加载器，但完整接管加载链路
 * （回调契约/abort/生命周期）风险很高。
 *
 * 本模块选择**附加式**方案：不改 hls.js 的加载路径，只在旁边并发预取**接下来的 N 个分片**，
 * 使 hls.js 真正去取时命中浏览器 HTTP 缓存（若源站/CDN 允许缓存）。
 *
 * 锚点（2026-11-25 线上修复）：
 *  **以"hls 正在加载的分片"为基准**（FRAG_LOADING），预取它后面的 N 个 —— 而不是以"正在播放的分片"
 *  为基准（FRAG_CHANGED）。后者永远落在 hls 已经缓冲好的区间里，白下流量；线上表现就是
 *  "刚开开关时并发了一下（全打在已缓冲分片上），之后一直是一个一个地拉"。
 *
 * 安全设计（四条）：
 *  1. **自检可缓存性**：首次预取后检查 `Cache-Control` 与校验器：
 *     - `no-store` ⇒ 完全不缓存，预取只会让流量翻倍 ⇒ **自我禁用**；
 *     - `no-cache` **且无** `ETag`/`Last-Modified` ⇒ 同样自我禁用（2026-12-11 加严）：
 *       `no-cache` 要重新校验，而盗版 CDN 大多不带校验器 ⇒ hls 重新请求拿到完整 200、
 *       不是 304 ⇒ 预取的 body 白费、总流量翻倍 ⇒ 比不开还慢；
 *     - `no-cache` **带**校验器 / `private` ⇒ **允许**（浏览器仍会存，命中校验得 304）。
 *  2. **在途合并**：同一 URL 只发一个请求（Map<url, Promise>），重复触发不重复下载。
 *  3. **可取消**（2026-11-25 评审补充）：每个请求都带 AbortController；**用户跳转/换 level/销毁/
 *     预取被裁剪**时立即 abort —— 否则会继续下载"用户已经跳过的分片"，纯浪费带宽。
 *  4. **有界**：并发上限 + 队列上限；被裁剪的条目会**连带取消**其底层请求，使 maxEntries 真正生效。
 *
 * 风险边界（如实标注）：若源站返回 `no-store`/`private`，本模块自行关闭，此时收益为 0
 * （但也不会造成额外流量）。
 */

export interface PrefetchFragment {
  url: string
  /** 分片时长（秒）。取自 hls.js 的 `frag.duration`。
   *
   * 用途：把「每路覆盖多少秒」换算成「预取多少片」（见 `computeAhead`）。
   * 缺失时退回 `ahead` 显式值，行为与旧版一致。 */
  duration?: number
}

/** 预取运行指标（P6，2026-12-15）。用于回答「预取到底有没有被 hls 复用」。
 *
 * 为什么必须在代码里埋点：这个模块此前只有一个 `active` 布尔（自检未禁用），
 * 无法回答「预取的分片有几成被 hls 真用上了」。用户报「预取没效果」时只能靠
 * devtools 截图肉眼推，无法验收 —— 详见 Harness
 * docs/05-播放器/4-web缓冲与预取/方案-web分片预取编排-2026-12-15.md §4。 */
export interface PrefetchStats {
  /** 累计发起的预取请求数 */
  issued: number
  /** 返回 200（真下载了 body） */
  hit: number
  /** 返回 304（已在缓存，预取没拿到 body —— 白跑一趟） */
  cached: number
  /** 非 2xx/3xx、网络错、超时 */
  failed: number
  /** hls 取用时命中「已预取分片」的次数（近似复用率分子） */
  consumed: number
  /** `consumed / issued`；issued=0 时为 0 */
  hitRate: number
  /** `cached / issued`：白跑率。该值越高说明越该让 hls 自己取 */
  wasteRate: number
  inflight: number
  ahead: number
  maxInflight: number
  disabled: boolean
  paused: boolean
}

export interface SegmentPrefetcher {
  /** 告知当前分片列表 —— 由 hls.js 的 LEVEL_LOADED 驱动；换 level 会取消在途预取 */
  onLevel(fragments: PrefetchFragment[]): void
  /** 告知 hls **正在加载**的分片下标 —— 由 FRAG_LOADING 驱动；发生跳转/换集时取消在途预取 */
  onLoading(index: number): void
  /** 档位变化时调整预取深度（0 = 清空并关闭） */
  setAhead(n: number): void
  /**
   * 档位变化时调整并发上限（2026-12-15 新增）。
   *
   * 为什么需要它：设置面板长期写着「流畅·并发2 / 极致·并发4」，但
   * `createSegmentPrefetcher` 一直没接收过 maxInflight（默认恒 2）⇒
   * 「极致·并发4」从未生效。此方法与 `setAhead` 配对，让 UI 文案成为事实。
   */
  setMaxInflight(n: number): void
  /** 读取运行指标（返回快照，非引用） */
  getStats(): PrefetchStats
  /**
   * 暂停/恢复预取（不取消在途、不重置水位）。
   *
   * 用途：播放进入缓冲（waiting）时暂停 —— 此刻用户正在等当前分片，预取只是抢带宽。
   * 恢复播放（playing/canplay）后自动接着预取原来该取的那几个。
   */
  setPaused(paused: boolean): void
  /** 该会话是否仍在预取（自检未禁用） */
  readonly active: boolean
  destroy(): void
}

interface Opts {
  /** 预取深度（片）——**保底值**。给了 `secondsPerLane` 且拿到了分片时长时，
   * 实际深度由「并发路数 × 每路秒数 ÷ 分片时长」算出，本值不再生效。 */
  ahead: number
  /** 并发上限（路） */
  maxInflight?: number
  /** 每路预取覆盖多少秒（2026-12-15 用户定：单路 60 s）。0/未传 = 不用秒数换算。 */
  secondsPerLane?: number
  /** 在途合并缓存上限（超出即裁剪并取消） */
  maxEntries?: number
}

/** 单个预取请求的最长等待：超时即中止，避免 inflight 卡死把后续预取全堵住。
 * 2026-12-15 由 30s 放宽到 40s：慢链路下单分片实测可超 30s（图上 1 MB / 10.6s，
 * 晚高峰更慢），30s 会把仍在下载的请求误杀，白费已传的字节。 */
const PREFETCH_TIMEOUT_MS = 40000

/** 预取起点：从正在加载的分片往后第 6 片才开始取（2026-12-15 用户定）。
 * 前 5 片留给 hls 自己取 —— 紧贴前沿必然与它抢同一片（线上实测同 URL 一条 fetch 一条 xhr）。 */
const SKIP_START = 6

/** 304 后跳窗的初始步长（片）。连续 304 时指数退避翻倍，封顶 SKIP_JUMP_MAX。 */
const SKIP_JUMP_BASE = 3
const SKIP_JUMP_MAX = 48

/** 跳窗水位硬上限（片）。 */
const SKIP_LIMIT = 200

/** 拿不到分片时长时，每路按多少片兜底（≈ 60 s @ 5 s/片）。
 * 不能为 0：调用方传 `ahead: 0`，那是「不用秒数换算时才看它」的占位值。 */
const FALLBACK_FRAGS_PER_LANE = 12

export function createSegmentPrefetcher(opts: Opts): SegmentPrefetcher {
  /** 保底预取深度（片）：无分片时长信息时用它；有时长时由 computeAhead 覆盖 */
  const aheadBase = Math.max(0, opts.ahead)
  /** 当前生效的预取深度（片）。 */
  let ahead = aheadBase
  // 并发上限（路）
  let maxInflight = Math.max(0, opts.maxInflight ?? 2)
  const secondsPerLane = Math.max(0, opts.secondsPerLane ?? 0)
  const maxEntries = opts.maxEntries ?? 12

  let fragments: PrefetchFragment[] = []
  let playing = -1
  /** 已经发起过预取的分片下标：防重复取。
   *
   * 2026-12-15 由「单调整数水位 prefetchedUpTo」改为 Set —— 旧写法有个真 bug：
   * 并发取 6 与 7 时，若 6 因并发满没发出去、7 发出去了，水位就停在 7，
   * **6 永远补不上**。Set 逐片记录才能准确表达「这片开始过了」。 */
  const startedIdx = new Set<number>()
  /** 已预取成功的分片下标（用于统计「hls 取用时命中预取」） */
  const prefetchedIdx = new Set<number>()
  /** 返回过 304 的 URL：这些分片已在浏览器缓存里，预取它们只会多插一次 revalidate */
  const cachedUrls = new Set<string>()
  /** 跳窗水位：`idx < skipUntil` 的片本轮不取 */
  let skipUntil = -1
  /** 当前跳窗步长（指数退避：连续 304 时翻倍，拿到 200 就复位） */
  let skipStep = SKIP_JUMP_BASE
  let disabled = false
  /** 暂停位：缓冲中为 true（不发起新预取，已有在途让它自然结束） */
  let paused = false
  let inflight = 0
  const pending = new Map<string, Promise<void>>()
  const controllers = new Map<string, AbortController>()

  /** 分片平均时长（取已给 duration 的片均值）；无时长信息返回 0。 */
  function avgDuration(): number {
    let sum = 0
    let n = 0
    for (const f of fragments) {
      if (f.duration && f.duration > 0) {
        sum += f.duration
        n += 1
      }
    }
    return n > 0 ? sum / n : 0
  }

  /** 按「并发路数 × 每路秒数 ÷ 平均分片时长」算预取深度。
   *
   * 2026-12-15 用户定：单路 60 s ⇒ 2 路 120 s / 4 路 240 s。
   * 并发越多覆盖越远 —— 因为并发快才来得及把远端也备好；
   * 单路只有 1 条流水线，铺太开反而每片都下不完。
   *
   * 拿不到分片时长时**不能**退回 aheadBase —— 调用方（usePlayer）传的 ahead 是 0，
   * 那样会静默关闭预取且无关卡可发现。改为按「每路 12 片」的保守值兜底（≈ 60 s @ 5 s/片）。 */
  function computeAhead(): number {
    if (maxInflight <= 0) return 0
    if (secondsPerLane <= 0) return aheadBase
    const d = avgDuration()
    if (d <= 0) {
      // 无时长信息：按片数兜底，保证预取不会因为「拿不到 duration」而默默死掉
      return Math.max(maxInflight, maxInflight * FALLBACK_FRAGS_PER_LANE)
    }
    return Math.max(maxInflight, Math.ceil((maxInflight * secondsPerLane) / d))
  }

  // ---- 指标（P6，2026-12-15）：用于回答「预取到底有没有被 hls 复用」 ----
  const stats = { issued: 0, hit: 0, cached: 0, failed: 0, consumed: 0 }

  /** 取消单个条目（从两张表移除 + abort 底层请求） */
  function drop(url: string, doAbort: boolean): void {
    if (pending.delete(url) && doAbort) {
      controllers.get(url)?.abort()
    }
    controllers.delete(url)
  }

  /** 全部取消：换 level / 跳转 / 销毁 / 关闭档位时调用 */
  function abortAll(): void {
    for (const c of controllers.values()) c.abort()
    controllers.clear()
    pending.clear()
  }

  function trim(): void {
    while (pending.size > maxEntries) {
      const first = pending.keys().next().value
      if (first === undefined) break
      // 裁剪时**必须连带取消**，否则 maxEntries 只约束了 Map 大小、约束不了在途流量
      drop(first, true)
    }
  }

  /**
   * 发起一个预取，返回"该分片是否已被覆盖"：
   *   true  = 本次发起成功，或已在途（pending 命中）；
   *   false = 因禁用/并发上限没发起 —— 调用方**不能**推进水位，否则这个分片永远补不上。
   */
  function prefetch(url: string, idx: number): boolean {
    if (disabled || paused) return false
    if (pending.has(url)) return true
    if (inflight >= maxInflight) return false
    const ctrl = new AbortController()
    controllers.set(url, ctrl)
    inflight += 1
    stats.issued += 1
    // 区分「超时中止」与「主动取消」：前者要计 failed，后者不能计
    let timedOut = false
    const timer = window.setTimeout(() => {
      timedOut = true
      ctrl.abort()
    }, PREFETCH_TIMEOUT_MS)
    const p = fetch(url, { credentials: 'omit', signal: ctrl.signal })
      .then((res) => {
        // 自检（2026-12-11 加严）：判「预取是否真能被 hls 复用」。
        //
        // 旧实现只拦 no-store，认为 no-cache「最多多一次 304」—— 但 304 的前提是源站
        // 带 ETag / Last-Modified。盗版 CDN 大多**不带校验器**，此时 hls 重新请求会拿到
        // 完整 200（不是 304）⇒ 预取下载的 body 白费，总流量翻倍 ⇒ 比不开还慢。
        // 这条正是「加了并发预取反而更慢」的主要成因之一。
        const cc = (res.headers.get('cache-control') || '').toLowerCase()
        const hasValidator = !!(res.headers.get('etag') || res.headers.get('last-modified'))
        const noStore = cc.includes('no-store')
        const noCacheNoValidator = cc.includes('no-cache') && !hasValidator
        if (noStore || noCacheNoValidator) {
          disabled = true
          abortAll()
          return
        }
        // ---- 304（2026-12-15）：该片已在浏览器缓存，预取拿不到 body ----
        //
        // 三件事：
        //  1. **不调 arrayBuffer** —— 304 没有 body
        //  2. 记入 cachedUrls —— 下轮直接跳过，不再问它
        //  3. **指数退避**：跳窗步长翻倍（3→6→12→24→48 封顶）
        //
        // 为何用退避而不是「连续 N 次就暂停」（原 P5）：连续 304 不一定意味「整集都缓存」——
        // 用户 seek 回去看时那一段本来就在缓存里，一暂停就把后续预取误杀了。
        // 退避比暂停安全且收敛更快：整段都缓存时几次就跳过整段，局部缓存时拿到 200 就复位。
        if (res.status === 304) {
          stats.cached += 1
          cachedUrls.add(url)
          const next = Math.min(idx + skipStep, playing + SKIP_LIMIT)
          if (next > skipUntil) skipUntil = next
          skipStep = Math.min(skipStep * 2, SKIP_JUMP_MAX)
          return
        }
        if (!res.ok) {
          stats.failed += 1
          return
        }
        stats.hit += 1
        prefetchedIdx.add(idx)
        skipStep = SKIP_JUMP_BASE // 拿到真数据 ⇒ 退回正常步长
        return res.arrayBuffer().then(() => undefined)
      })
      .catch(() => {
        // 只有**真错误**才计 failed：超时（定时器主动 abort）与网络错。
        // 2026-12-15 修：原实现无条件 +1，把 seek / trim / destroy 的主动 abort
        // 也当成了失败 ⇒ `failed` 虚高，指标不能用于判断“预取是不是总在错”。
        if (timedOut || !ctrl.signal.aborted) stats.failed += 1
      })
      .finally(() => {
        window.clearTimeout(timer)
        inflight = Math.max(0, inflight - 1)
        pending.delete(url)
        controllers.delete(url)
        // 只有**未被取消**的才记「已发起」。
        //
        // 2026-12-15 修：此前在 `prefetch` 成功时就 `startedIdx.add(idx)`，而 `abortAll`
        // （seek / 裁剪 / 超时）取消在途后 idx 仍在集合里 ⇒ 这片**永远不会被重取** = 静默漏取。
        // 现在 abort 的不记录，让它在下一次 pump 里重新发起。
        if (!ctrl.signal.aborted) startedIdx.add(idx)
        // 腾出并发位就立刻补下一个（disabled 时 pump 内部直接返回）
        pump()
      })
    pending.set(url, p)
    trim()
    return true
  }

  function pump(): void {
    if (disabled || paused || ahead <= 0 || playing < 0 || fragments.length === 0) return
    // 起点取「当前位置 + 6」与「跳窗水位」的**较大者**（2026-12-15）。
    //
    // 为何不能只用 `playing + SKIP_START`：304 退避后 `skipUntil` 是**绝对下标**，
    // 可能远超窗口上界 `playing + SKIP_START + ahead`（例：ahead=24、退避到 48 ⇒ 窗口全跳空）。
    // 那会让预取停摆直到播放追上，而「探测跳过的区段尽头」恰恰是应该立即做的事 ——
    // 否则前方未缓存的片等到 hls 快到了才开始取，已经晚了。
    const from = Math.max(playing + SKIP_START, skipUntil)
    const last = Math.min(from + ahead, fragments.length)
    for (let idx = from; idx < last; idx += 1) {
      if (inflight >= maxInflight) break // 并发位满了，剩下的等腾位再取
      // 注：不再判断 `idx < skipUntil` —— 起点已取 max(…, skipUntil)，那条件是死代码。
      if (startedIdx.has(idx)) continue // 已经发起过 ⇒ 不重复取
      const f = fragments[idx]
      if (!f?.url) continue
      // 已知在缓存 ⇒ 直接跳过并按退避步长推进水位（不白花一个 RTT）
      if (cachedUrls.has(f.url)) {
        const next = Math.min(idx + skipStep, playing + SKIP_LIMIT)
        if (next > skipUntil) skipUntil = next
        skipStep = Math.min(skipStep * 2, SKIP_JUMP_MAX)
        continue
      }
      if (prefetch(f.url, idx)) continue // 发起成功/已在途：成功的在 finally 里记录
    }
  }

  return {
    onLevel(list: PrefetchFragment[]): void {
      fragments = Array.isArray(list) ? list : []
      // 换 level（清晰度切换）⇒ 旧 level 的分片 URL 基本作废，取消在途，水位清零
      abortAll()
      startedIdx.clear()
      skipUntil = -1
      skipStep = SKIP_JUMP_BASE
      cachedUrls.clear()
      prefetchedIdx.clear()
      ahead = computeAhead() // 新 level 的分片时长可能不同 ⇒ 重算深度
      pump()
    },
    onLoading(index: number): void {
      // 命中统计（P6）：hls 要取的分片，之前预取过 ⇒ 计一次 consumed
      if (prefetchedIdx.has(index)) {
        stats.consumed += 1
        prefetchedIdx.delete(index) // 同一片只算一次
      }
      // seek 判据：**正常推进只会是 +1**（2026-12-15）。
      //
      // 旧判据 `|index-playing| > ahead+SKIP_START+1` 漏掉了「小幅前跳」：
      // 例：缓存区 [0,50] 探到 skipUntil=48，用户从 10 seek 到 15（只前跳 5，旧判据不触发），
      // 新窗口 [21,45] 会被 `skipUntil=48` 全部压住 ⇒ **误跳过一段未缓存的片**。
      // 改成「只要不是 +1 就当作位置跳变」，重置探索结论，不再用旧位置的结论约束新位置。
      // index===playing 是同片重复通知（不是 seek），index===playing+1 是正常推进；
      // 其余才是位置跳变。
      const isSeek = playing >= 0 && index !== playing && index !== playing + 1
      if (isSeek) {
        abortAll()
        // 旧位置的探索结论作废：新位置缓存状态未知，不能沿用 skipUntil / 退避步长。
        skipUntil = -1
        skipStep = SKIP_JUMP_BASE
        // 但 startedIdx / cachedUrls **保留**：它们是「已做过的事」，与位置无关 ——
        // seek 回旧位置时不必重新探测、不必重取（清了只会白花流量）。
      }
      playing = index
      pump()
    },
    setAhead(n: number): void {
      // ⚠️ 2026-12-15 起这是**强制覆盖**：直接设片数，绕过 secondsPerLane 换算。
      // 正常档位切换请用 `setMaxInflight`（它会按「路数 × 秒数 ÷ 分片时长」重算）。
      // 保留本方法只为兼容测试与特殊场景（如手动锁定片数）。
      const next = Math.max(0, n)
      if (next === ahead) return
      ahead = next
      startedIdx.clear()
      skipUntil = -1
      skipStep = SKIP_JUMP_BASE
      if (ahead === 0) {
        abortAll() // 已含 clear
        return
      }
      pump()
    },
    setMaxInflight(n: number): void {
      const next = Math.max(0, n)
      if (next === maxInflight) return
      maxInflight = next
      // 路数变了 ⇒ 预取深度跟着重算（4 路 240 s 比 2 路 120 s 铺得更远）
      ahead = computeAhead()
      if (ahead === 0) {
        abortAll()
        return
      }
      pump()
    },
    getStats(): PrefetchStats {
      const issued = stats.issued
      return {
        issued,
        hit: stats.hit,
        cached: stats.cached,
        failed: stats.failed,
        consumed: stats.consumed,
        hitRate: issued > 0 ? stats.consumed / issued : 0,
        wasteRate: issued > 0 ? stats.cached / issued : 0,
        inflight,
        ahead,
        maxInflight,
        disabled,
        paused
      }
    },
    setPaused(next: boolean): void {
      if (paused === next) return
      paused = next
      // 恢复时立刻补上暂停期间该取的（pump 内部会按水位跳过已取过的）
      if (!paused) pump()
    },
    get active(): boolean {
      return !disabled && ahead > 0
    },
    destroy(): void {
      abortAll()
      fragments = []
      playing = -1
      disabled = true
    }
  }
}
