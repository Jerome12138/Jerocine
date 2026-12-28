/**
 * 端侧播放测速（浏览器直连）—— 播放页线路测速 与 后台采集页「测播放」共用。
 *
 * 2026-12-28 改口径（用户反馈「测速几百 ms 的源播放反而更卡」）：旧实现只量「首个分片的
 * 首字节到达时间(TTFB)」就 abort —— 三处失真：
 *   ① 只量首字节延迟、不量吞吐：中间盒/聚合源 TTFB 也能很快（响应头先到、正文字节涓流），
 *      而播放卡不卡取决于**下完一片要多久**；
 *   ② 只量第一个分片：多数源首片偏小偏短（2~4s），且最常被 CDN 边缘缓存；正式播放要拉的
 *      中间段常常是它的几倍大（实测同集首片 117KB vs 中段 985KB）；
 *   ③ 不除分片时长：A 源 2s/片、B 源 8s/片，同样耗时对 B 宽裕得多 —— 直接比 ms 会把
 *      「片短」的源排到后面，「片长」的源排到前面。
 *
 * 新口径：读清单 → 取「靠中间的一片」→ 下完（流式读，最多采 256KB）计时 → 归一到
 * 「**每 5 秒内容**需要多少 ms 下载完」（越小越有余量；≥5000ms 即追不上实时播放，必然卡）。
 * 分片要 CORS 可读（hls.js 在浏览器里本来也要求 CORS 才能播）；不透明响应（无 CORS，
 * 只有 Safari 原生 HLS 能播的源）退回旧 TTFB 口径按同一把尺折算 —— 只能当偏乐观的下界。
 */
const reM3u8 = /\.m3u8(\?|#|$)/i

/** 归一口径：每 5 秒内容 */
export const PER_SECONDS = 5
/** 单片最多采样字节（大分片只读前 256KB，按 Content-Length 外推总耗时，省流量） */
export const SAMPLE_BYTES = 256 * 1024
/** 单片测速超时（比旧 TTFB 的 8s 放宽：要把样本字节下完） */
const SEGMENT_TIMEOUT_MS = 20_000
/** 清单拉取超时 */
const PLAYLIST_TIMEOUT_MS = 8000

/** 限时读取文本（需源带 CORS 头） */
async function fetchText(url: string, timeoutMs = PLAYLIST_TIMEOUT_MS): Promise<string> {
  const ctrl = new AbortController()
  const timer = window.setTimeout(() => ctrl.abort(), timeoutMs)
  try {
    const resp = await fetch(url, { signal: ctrl.signal, cache: 'no-store' })
    if (!resp.ok) return ''
    return await resp.text()
  } catch {
    return ''
  } finally {
    window.clearTimeout(timer)
  }
}

/** 清单里第一条 URI（跳注释/空行）—— master 清单用它选变体 */
function firstUri(text: string): string {
  for (const line of text.split('\n')) {
    const l = line.trim()
    if (l && !l.startsWith('#')) return l
  }
  return ''
}

/**
 * 从清单拿到**媒体清单**（master 清单下钻一层）与基准地址。
 * 媒体清单 = 不含 #EXT-X-STREAM-INF、含分片 URI 的那份。
 */
export async function resolveMediaPlaylist(
  playlistUrl: string,
  depth = 0
): Promise<{ text: string; base: string } | null> {
  if (depth > 2) return null
  const text = await fetchText(playlistUrl)
  if (!text) return null
  if (/#EXT-X-STREAM-INF/i.test(text)) {
    const uri = firstUri(text)
    if (!uri) return null
    let abs = ''
    try {
      abs = new URL(uri, playlistUrl).href
    } catch {
      return null
    }
    if (reM3u8.test(abs)) return resolveMediaPlaylist(abs, depth + 1)
    return null
  }
  if (firstUri(text) && reM3u8.test(firstUri(text))) {
    // 媒体清单指向的仍是 m3u8（嵌套）→ 继续下钻；否则下面由 parseMediaSegments 当普通分片
    try {
      const abs = new URL(firstUri(text), playlistUrl).href
      if (reM3u8.test(abs)) return resolveMediaPlaylist(abs, depth + 1)
    } catch {
      /* 落到下方按本清单解析 */
    }
  }
  return { text, base: playlistUrl }
}

export interface MediaSegment {
  /** 分片绝对 URL */
  url: string
  /** 分片时长（秒，取自 #EXTINF；缺失为 0） */
  duration: number
  /** #EXT-X-BYTERANGE 分片的字节区间（同文件多区间）；无 = 整片（2026-12-29） */
  range?: { offset: number; length: number }
}

/** 解析媒体清单的分片列表（#EXTINF 后的第一条 URI；#EXT-X-BYTERANGE 挂到其后的分片） */
export function parseMediaSegments(text: string, base: string): MediaSegment[] {
  const out: MediaSegment[] = []
  let dur = 0
  let range: { offset: number; length: number } | undefined
  let prevEnd = 0 // 无 @offset 时紧接上一区间
  for (const raw of text.split('\n')) {
    const l = raw.trim()
    if (!l) continue
    if (l.startsWith('#EXTINF')) {
      const m = /#EXTINF:\s*([0-9.]+)/.exec(l)
      dur = m ? Number(m[1]) : 0
      continue
    }
    if (l.startsWith('#EXT-X-BYTERANGE')) {
      const m = /#EXT-X-BYTERANGE:\s*(\d+)(?:@(\d+))?/.exec(l)
      if (m) {
        const length = Number(m[1])
        const offset = m[2] !== undefined ? Number(m[2]) : prevEnd
        if (length > 0) range = { offset, length }
      }
      continue
    }
    if (l.startsWith('#')) continue
    try {
      const seg: MediaSegment = { url: new URL(l, base).href, duration: dur }
      if (range) {
        seg.range = range
        prevEnd = range.offset + range.length
        range = undefined
      }
      out.push(seg)
    } catch {
      /* 坏行跳过 */
    }
    dur = 0
  }
  return out
}

/**
 * 测速顺序（2026-12-29 用户口径）：**当前源排最后**。
 *
 * 当前源正在前台播放/缓冲，测它要下 256KB 会与播放抢同一条链路（同一源的带宽）→ 延后到
 * 其它源都测完再测；其它源与当前源各自独立带宽（瓶颈在源侧不在端侧网速），无需错峰。
 */
export function orderSourcesForMeasure<T extends { id: string }>(
  sources: readonly T[],
  currentId: string
): T[] {
  const others: T[] = []
  const current: T[] = []
  for (const s of sources) (s.id === currentId ? current : others).push(s)
  return [...others, ...current]
}

/**
 * 取「靠中间的一片」当样本。
 * 为什么不是首片：见文件头 ② —— 首片常偏小/偏短且最常被边缘缓存；中间段才代表正式播放。
 */
export function pickMeasureSegment(segs: MediaSegment[]): MediaSegment | null {
  if (!segs.length) return null
  return segs[Math.floor(segs.length / 2)] ?? null
}

/** 流式读最多 maxBytes 字节；无流实现则整个读完（返回实际字节数） */
async function readBounded(resp: Response, maxBytes: number): Promise<number> {
  const body = resp.body as ReadableStream<Uint8Array> | null | undefined
  if (body && typeof body.getReader === 'function') {
    const reader = body.getReader()
    let bytes = 0
    try {
      while (bytes < maxBytes) {
        const { done, value } = await reader.read()
        if (done) break
        if (value) bytes += value.byteLength
      }
    } catch {
      /* 读到一半断流：按已读字节算 */
    } finally {
      try {
        await reader.cancel()
      } catch {
        /* ignore */
      }
    }
    return bytes
  }
  try {
    const buf = await resp.arrayBuffer()
    return buf.byteLength
  } catch {
    return 0
  }
}

/**
 * 旧口径（TTFB，不透明响应兜底）：no-cors 请求，拿到响应头即 abort。
 * 看不到状态码/正文，只代表「可达 + 首字节延迟」；用于无 CORS 的源（仅 Safari 原生 HLS 可播）。
 */
async function measureTtfbNoCors(segUrl: string, timeoutMs = PLAYLIST_TIMEOUT_MS): Promise<number> {
  const ctrl = new AbortController()
  const timer = window.setTimeout(() => ctrl.abort(), timeoutMs)
  const t0 = performance.now()
  try {
    await fetch(segUrl, { mode: 'no-cors', cache: 'no-store', signal: ctrl.signal })
    return Math.round(performance.now() - t0)
  } catch {
    return -1
  } finally {
    window.clearTimeout(timer)
  }
}

/**
 * 单片下载测速：CORS 可读时下完（或采 256KB 按 Content-Length 外推）得「整片耗时」，
 * 再折成「每 5 秒内容需要多少 ms」；不可读时退回 TTFB 口径按同尺折算。
 * 返回 -1 = 测不到。
 */
async function measureSegmentCost(seg: MediaSegment): Promise<number> {
  const dur = seg.duration > 0 ? seg.duration : PER_SECONDS
  const ctrl = new AbortController()
  const timer = window.setTimeout(() => ctrl.abort(), SEGMENT_TIMEOUT_MS)
  const t0 = performance.now()
  try {
    // BYTERANGE 分片（同一文件多区间）：带 Range 只取该区间（Range 是 CORS 安全头，不会触发预检）
    const init: RequestInit = { signal: ctrl.signal, cache: 'no-store' }
    if (seg.range) {
      init.headers = {
        Range: `bytes=${seg.range.offset}-${seg.range.offset + seg.range.length - 1}`
      }
    }
    const resp = await fetch(seg.url, init)
    if (!resp.ok) return -1
    // 区间分片的期望总长就是区间长度（服务器忽略 Range 回 200 整文件也不按整文件外推）
    const total = seg.range
      ? seg.range.length
      : Number(resp.headers?.get?.('content-length') ?? 0) || 0
    const cap = seg.range ? Math.min(SAMPLE_BYTES, seg.range.length) : SAMPLE_BYTES
    // 读到一半超时/断流: readBounded 吞了错误 —— 按已读字节外推会得到一个很大的数值
    // （超慢源、排最后），与安卓 SourceProbeHelper.measureSegment 同语义，不判「测速失败」
    const bytes = await readBounded(resp, cap)
    const elapsed = performance.now() - t0
    if (bytes <= 0 || elapsed <= 0) return -1
    const fullMs = total > bytes ? (elapsed * total) / bytes : elapsed
    return Math.max(1, Math.round((fullMs * PER_SECONDS) / dur))
  } catch {
    // 拿到响应头之前就超时/失败（连个字节都没有）→ -1，不再走 TTFB 兜底
    if (ctrl.signal.aborted) return -1
    // CORS 不可读 / 网络错 → 旧 TTFB 口径（同尺折算，偏乐观的下界; 自带独立计时器）
    const ttfb = await measureTtfbNoCors(seg.url)
    return ttfb < 0 ? -1 : Math.max(1, Math.round((ttfb * PER_SECONDS) / dur))
  } finally {
    window.clearTimeout(timer)
  }
}

/** 展示文案：折成「每秒内容的 ms 数」并简写 —— 1048（每 5 秒）→「210ms」
 *  （2026-12-28 用户口径：只写 Nms，不写「/每秒」—— 既长又容易误解）;
 *  ≥1000ms 改显示秒并保留一位小数: 6526 → 1305 → 「1.3s」 */
export function speedLabel(msPer5s: number): string {
  const perSec = Math.max(1, Math.round(msPer5s / PER_SECONDS))
  if (perSec >= 1000) return `${(perSec / 1000).toFixed(1)}s`
  return `${perSec}ms`
}

/**
 * 单线路测速。返回「每 5 秒内容需要多少 ms 下载完」(越小越好)，失败返回 -1：
 *   读清单（master 下钻一层）→ 取中间分片 → 下载计时 → 按分片时长归一。
 */
export async function measureLine(link: string): Promise<number> {
  if (!reM3u8.test(link)) return -1
  const media = await resolveMediaPlaylist(link)
  if (!media) return -1
  const seg = pickMeasureSegment(parseMediaSegments(media.text, media.base))
  if (!seg) return -1
  return measureSegmentCost(seg)
}
