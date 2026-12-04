import { describe, it, expect, afterEach, beforeEach, vi } from 'vitest'
import { dispatchLiveCatalog, dispatchNativeLiveForRoute } from './nativeLive'

const BRIDGE_KEY = 'JerocinePlayer' as const

function installBridge(invoke: (m: string, a: string) => string): void {
  ;(window as unknown as Record<string, unknown>)[BRIDGE_KEY] = { invoke }
}

function lastCfg(invoke: ReturnType<typeof vi.fn>): Record<string, unknown> {
  return JSON.parse(invoke.mock.calls[0]![1] as string) as Record<string, unknown>
}

/* ---------------- 点频道：目录自取派发 ---------------- */

describe('dispatchLiveCatalog：点频道 → 原生直播播放器（目录自取）', () => {
  afterEach(() => {
    delete (window as unknown as Record<string, unknown>)[BRIDGE_KEY]
  })

  it('无原生桥 → 不派发（浏览器里走 hls.js）', () => {
    expect(dispatchLiveCatalog('CCTV1', 2, 3)).toBe(false)
  })

  it('载荷不带任何源/频道数据，只带起播提示 + 目录自取标志', () => {
    const invoke = vi.fn(() => '{"ok":true}')
    installBridge(invoke)

    expect(dispatchLiveCatalog('CCTV1', 2, 3)).toBe(true)

    expect(invoke).toHaveBeenCalledWith('playPlaylist', expect.any(String))
    const cfg = lastCfg(invoke)
    // 2026-12-04 用户定稿：频道数据只由播放器自己拉。
    // 前端不再拼 episodes（以前漏传 group 会让分组列退化成唯一「全部频道」）。
    expect(cfg.sources).toEqual([])
    expect(cfg.catalog).toBe(true)
    expect(cfg.isLive).toBe(true)
    // 起播提示：用户点的源/频道，播放器拉到目录后按它定位
    expect(cfg.currentSourceId).toBe('2')
    expect(cfg.startIndex).toBe(3)
    expect(cfg.filmName).toBe('CCTV1')
    // 直播不写影视历史
    expect(cfg.filmId).toBe('')
  })

  it('来源 id 缺省（0）→ 不传提示，交给播放器按「上次观看」定位', () => {
    const invoke = vi.fn(() => '{"ok":true}')
    installBridge(invoke)
    dispatchLiveCatalog('直播', 0, 0)
    expect(lastCfg(invoke).currentSourceId).toBe('')
  })

  it('负下标钳到 0（调用方传 -1 时不要越界）', () => {
    const invoke = vi.fn(() => '{"ok":true}')
    installBridge(invoke)
    dispatchLiveCatalog('直播', 0, -5)
    expect(lastCfg(invoke).startIndex).toBe(0)
  })
})

/* ---------------- 路由守卫：进 /live 直接派发 ---------------- */

describe('dispatchNativeLiveForRoute：/live 守卫派发（目录自取）', () => {
  beforeEach(() => {
    localStorage.clear()
  })

  afterEach(() => {
    delete (window as unknown as Record<string, unknown>)[BRIDGE_KEY]
  })

  it('无原生桥 → false（放行网页内播放）', async () => {
    expect(await dispatchNativeLiveForRoute()).toBe(false)
  })

  it('有桥 → 立刻派发, 载荷只带 catalog 标志, 不预拉任何数据', async () => {
    const invoke = vi.fn(() => '{"ok":true}')
    installBridge(invoke)

    expect(await dispatchNativeLiveForRoute()).toBe(true)

    expect(invoke).toHaveBeenCalledTimes(1)
    const cfg = lastCfg(invoke)
    // 壳层零等待：没有任何源/频道数据，播放器自己拉（先拉上次看的源）
    expect(cfg.sources).toEqual([])
    expect(cfg.catalog).toBe(true)
    expect(cfg.isLive).toBe(true)
  })
})
