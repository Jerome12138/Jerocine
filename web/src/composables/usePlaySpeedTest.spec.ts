import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import {
  measureLine,
  resolveMediaPlaylist,
  parseMediaSegments,
  pickMeasureSegment,
  speedLabel,
  PER_SECONDS,
  SAMPLE_BYTES
} from './usePlaySpeedTest'

/**
 * 端侧播放测速（2026-12-28 改口径）。
 * 旧口径只量首片 TTFB → 「几百 ms 的源播起来反而更卡」；新口径量中间分片整片下载耗时，
 * 按分片时长归一到「每 5 秒内容需要多少 ms」。这里锁住三件事：
 *   ① 取「靠中间的分片」而不是首片；
 *   ② master 清单下钻一层拿到媒体清单；
 *   ③ 按分片时长归一（片长不同的源才有可比性），以及 CORS 不可读时的 TTFB 兜底。
 */

const MASTER = '#EXTM3U\n#EXT-X-STREAM-INF:PROGRAM-ID=1,BANDWIDTH=800000\n2000k/hls/index.m3u8\n'
const MEDIA = [
  '#EXTM3U',
  '#EXT-X-VERSION:3',
  '#EXTINF:4.000000,',
  'seg000.ts',
  '#EXTINF:2.000000,',
  'seg001.ts',
  '#EXTINF:4.000000,',
  'seg002.ts',
  '#EXTINF:8.000000,',
  'seg003.ts',
  '#EXTINF:2.000000,',
  'seg004.ts'
].join('\n')

interface FetchCall {
  url: string
  init?: RequestInit
}

/** 可编程的 fetch 桩：按 URL 返回文本/分片字节；记录调用 */
function installFetch(handlers: {
  text?: (url: string) => string | null
  segment?: (url: string, init?: RequestInit) => Promise<Response>
}): FetchCall[] {
  const calls: FetchCall[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input)
      calls.push({ url, init })
      // no-cors TTFB 兜底分支
      if (init?.mode === 'no-cors') {
        return new Response(null, { status: 200 })
      }
      const t = handlers.text?.(url)
      if (t !== null && t !== undefined) {
        return new Response(t, { status: 200 })
      }
      if (handlers.segment) return handlers.segment(url, init)
      return new Response('', { status: 404 })
    })
  )
  return calls
}

/** 构造一个带 body 流的分片响应（可指定 content-length 与「真实整片大小」） */
function segmentResponse(bytes: number, contentLength?: number): Response {
  const body = new ReadableStream<Uint8Array>({
    start(controller) {
      controller.enqueue(new Uint8Array(bytes))
      controller.close()
    }
  })
  const headers = new Headers()
  if (contentLength !== undefined) headers.set('content-length', String(contentLength))
  return new Response(body, { status: 200, headers })
}

afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('usePlaySpeedTest — 清单解析', () => {
  beforeEach(() => {
    localStorage.clear()
  })

  it('parseMediaSegments: EXTINF 时长与 URI 配对、相对地址绝对化', () => {
    const segs = parseMediaSegments(MEDIA, 'https://cdn.example.com/a/index.m3u8')
    expect(segs).toHaveLength(5)
    expect(segs[0]!.url).toBe('https://cdn.example.com/a/seg000.ts')
    expect(segs[0]!.duration).toBe(4)
    expect(segs[3]!.duration).toBe(8)
    expect(segs[4]!.duration).toBe(2)
  })

  it('pickMeasureSegment: 取中间那片（不是首片 —— 首片常偏小/偏短且最易被边缘缓存）', () => {
    const segs = parseMediaSegments(MEDIA, 'https://cdn.example.com/a/index.m3u8')
    const picked = pickMeasureSegment(segs)
    expect(picked?.url).toBe('https://cdn.example.com/a/seg002.ts')
    expect(picked).not.toBe(segs[0])
    // 空表 → null
    expect(pickMeasureSegment([])).toBeNull()
  })

  it('resolveMediaPlaylist: master 清单下钻一层拿媒体清单', async () => {
    installFetch({
      text: (url) => {
        if (url.endsWith('/2000k/hls/index.m3u8')) return MEDIA
        if (url.endsWith('/index.m3u8')) return MASTER
        return null
      }
    })
    const media = await resolveMediaPlaylist('https://cdn.example.com/a/index.m3u8')
    expect(media?.base).toBe('https://cdn.example.com/a/2000k/hls/index.m3u8')
    expect(media?.text).toContain('#EXTINF')
  })
})

describe('usePlaySpeedTest — 新口径：每 5 秒内容下载耗时', () => {
  it('整片可读（Content-Length = 实际读完）→ 耗时按分片时长归一', async () => {
    // 让性能时间可控：每次 performance.now() 递增 200ms（读 1 次 + 返回时 1 次）
    let t = 0
    vi.spyOn(performance, 'now').mockImplementation(() => (t += 200))
    installFetch({
      text: (url) => (url.endsWith('.m3u8') ? MEDIA : null),
      segment: (url) => {
        // 中间分片 seg002：4s，1000 字节
        expect(url.endsWith('seg002.ts')).toBe(true)
        return Promise.resolve(segmentResponse(1000, 1000))
      }
    })
    const v = await measureLine('https://cdn.example.com/a/index.m3u8')
    // 耗时 200ms（t0=200 → 读完后 now=400 → elapsed=200）for 4s 内容 → 每 5s = 250ms
    expect(v).toBe(Math.round((200 * PER_SECONDS) / 4))
  })

  it('大分片只采 SAMPLE_BYTES 前缀，按 Content-Length 外推整片耗时（省流量）', async () => {
    const t: number[] = [0, 400] // t0, 读完后
    let i = 0
    vi.spyOn(performance, 'now').mockImplementation(() => t[Math.min(i++, t.length - 1)]!)
    installFetch({
      text: (url) => (url.endsWith('.m3u8') ? MEDIA : null),
      segment: () =>
        Promise.resolve(
          // 前端只读 SAMPLE_BYTES 就 cancel；Content-Length 声称整片是它的 4 倍
          segmentResponse(SAMPLE_BYTES, SAMPLE_BYTES * 4)
        )
    })
    const v = await measureLine('https://cdn.example.com/a/index.m3u8')
    // 采样耗时 400ms → 整片 ≈ 1600ms（4s 内容）→ 每 5s ≈ 2000ms
    expect(v).toBe(Math.round(((400 * 4) * PER_SECONDS) / 4))
  })

  it('CORS 不可读（fetch 抛错）→ 退回 TTFB 口径按同尺折算（偏乐观的下界）', async () => {
    const calls = installFetch({
      text: (url) => (url.endsWith('.m3u8') ? MEDIA : null),
      segment: (_url, init) => {
        if (init?.mode === 'no-cors') return Promise.resolve(new Response(null, { status: 200 }))
        return Promise.reject(new TypeError('Failed to fetch')) // 模拟 CORS 被拒
      }
    })
    const v = await measureLine('https://cdn.example.com/a/index.m3u8')
    expect(v).toBeGreaterThan(0)
    expect(calls.some((c) => c.init?.mode === 'no-cors')).toBe(true)
  })

  it('非 m3u8 / 清单拉不到 / 无分片 → -1', async () => {
    expect(await measureLine('https://cdn.example.com/a.mp4')).toBe(-1)
    installFetch({ text: () => null })
    expect(await measureLine('https://cdn.example.com/a/index.m3u8')).toBe(-1)
    installFetch({ text: () => '#EXTM3U\n#EXT-X-ENDLIST\n' })
    expect(await measureLine('https://cdn.example.com/a/index.m3u8')).toBe(-1)
  })
})

describe('speedLabel — 展示折到每秒（简写 Nms / ≥1000ms 显示 x.xs）', () => {
  it('每 5 秒 ms ÷ 5 四舍五入', () => {
    expect(speedLabel(1048)).toBe('210ms')
    expect(speedLabel(500)).toBe('100ms')
    expect(speedLabel(100)).toBe('20ms')
  })

  it('≥1000ms 改显示秒（一位小数）', () => {
    expect(speedLabel(5000)).toBe('1.0s') // 1000ms 每秒
    expect(speedLabel(6526)).toBe('1.3s') // 1305 → 1.305 → 1.3
    expect(speedLabel(25000)).toBe('5.0s')
    // 999ms 仍走 ms
    expect(speedLabel(4995)).toBe('999ms')
  })

  it('极小值下限 1ms（不出现 0ms）', () => {
    expect(speedLabel(1)).toBe('1ms')
    expect(speedLabel(2)).toBe('1ms')
  })
})
