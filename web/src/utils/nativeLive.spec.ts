import { describe, it, expect, afterEach, beforeEach, vi } from 'vitest'
import { buildLivePlaylistCfg, dispatchNativeLive, dispatchNativeLiveForRoute } from './nativeLive'
import type { LiveChannel, LiveSource } from '@/types/live'

const ch = (name: string, url = `http://s/${name}`): LiveChannel => ({ name, group: '', logo: '', url })
const src = (id: number, name: string): LiveSource => ({ id, name })

const BRIDGE_KEY = 'JerocinePlayer' as const

function installBridge(invoke: (m: string, a: string) => string): void {
  ;(window as unknown as Record<string, unknown>)[BRIDGE_KEY] = { invoke }
}

describe('buildLivePlaylistCfg：直播 → playPlaylist 映射', () => {
  it('源 → 播放器源, 频道 → 集; 选中当前源, 起始下标透传', () => {
    const cfg = buildLivePlaylistCfg(
      [src(1, 'A'), src(2, 'B')],
      new Map([
        [1, [ch('a1'), ch('a2')]],
        [2, [ch('b1')]]
      ]),
      1,
      1
    )!
    expect(cfg.sources.map((s) => s.id)).toEqual(['1', '2'])
    expect(cfg.currentSourceId).toBe('1')
    expect(cfg.startIndex).toBe(1)
    // 非数字 filmId：不写影视历史
    expect(cfg.filmId).toBe('')
    // group/tvgId/tvgName 必须一起透传：分组列与指南列原生侧全靠这三项
    expect(cfg.sources[0]!.episodes[0]).toEqual({
      url: 'http://s/a1',
      title: 'a1',
      group: '',
      tvgId: '',
      tvgName: 'a1'
    })
  })

  it('未命中当前源 → 回落第一个可用源; 越界下标钳制', () => {
    const cfg = buildLivePlaylistCfg([src(1, 'A'), src(2, 'B')], new Map([[2, [ch('b1')]]]), 1, 99)!
    expect(cfg.currentSourceId).toBe('2')
    expect(cfg.startIndex).toBe(0)
  })

  it('剔除无频道/空地址的源; 全不可播 → null', () => {
    expect(buildLivePlaylistCfg([src(1, 'A')], new Map([[1, [ch('x', '')]]]), 1, 0)).toBeNull()
    expect(buildLivePlaylistCfg([], new Map(), 0, 0)).toBeNull()
    const cfg = buildLivePlaylistCfg([src(1, 'A'), src(2, 'B')], new Map([[2, [ch('b1')]]]), 1, 0)!
    expect(cfg.sources.map((s) => s.id)).toEqual(['2'])
  })

  it('分组 / EPG 键透传（否则原生分组列只剩「全部频道」、指南列永远空）', () => {
    const withGroup: LiveChannel = {
      name: 'CCTV1',
      group: '央视',
      logo: '',
      url: 'migu://1?f=flv',
      tvgId: 'cctv1',
      tvgName: 'CCTV1综合'
    }
    const cfg = buildLivePlaylistCfg([src(1, 'A')], new Map([[1, [withGroup]]]), 1, 0)!
    expect(cfg.sources[0]!.episodes[0]).toEqual({
      url: 'migu://1?f=flv',
      title: 'CCTV1',
      group: '央视',
      tvgId: 'cctv1',
      tvgName: 'CCTV1综合'
    })
  })

  it('频道名为空 → 兜底「频道」', () => {
    const cfg = buildLivePlaylistCfg([src(1, 'A')], new Map([[1, [ch('')]]]), 1, 0)!
    expect(cfg.sources[0]!.episodes[0]!.title).toBe('频道')
  })

  it('载荷带 isLive=true（Q③: 原生播放器据此隐藏进度行/禁 seek/短路预取）', () => {
    const cfg = buildLivePlaylistCfg([src(1, 'A')], new Map([[1, [ch('a1')]]]), 1, 0)!
    expect(cfg.isLive).toBe(true)
  })
})

describe('dispatchNativeLive：桥在场才派发', () => {
  afterEach(() => {
    delete (window as unknown as Record<string, unknown>)[BRIDGE_KEY]
  })

  it('无原生桥 → 不派发(false)', () => {
    expect(dispatchNativeLive([src(1, 'A')], new Map([[1, [ch('a1')]]]), 1, 0)).toBe(false)
  })

  it('有原生桥 → invoke("playPlaylist", cfg) 并返回 true', () => {
    const invoke = vi.fn(() => '{"ok":true}')
    installBridge(invoke)

    expect(dispatchNativeLive([src(1, 'A')], new Map([[1, [ch('a1')]]]), 1, 0, 'CCTV1')).toBe(true)

    expect(invoke).toHaveBeenCalledWith('playPlaylist', expect.any(String))
    const cfg = JSON.parse(invoke.mock.calls[0]![1] as string) as ReturnType<typeof buildLivePlaylistCfg> & {
      filmName: string
    }
    expect(cfg!.currentSourceId).toBe('1')
    expect(cfg!.filmName).toBe('CCTV1')
    // 派发到原生桥的 JSON 同样要带 isLive 标志（JerocineBridge 读它写 EXTRA）
    expect(cfg!.isLive).toBe(true)
  })

  it('有桥但无可用频道 → 不派发', () => {
    const invoke = vi.fn(() => '{"ok":true}')
    installBridge(invoke)
    expect(dispatchNativeLive([src(1, 'A')], new Map(), 1, 0)).toBe(false)
    expect(invoke).not.toHaveBeenCalled()
  })
})

/* ---------------- 路由守卫用：目录自取派发 ---------------- */

describe('dispatchNativeLiveForRoute：/live 守卫派发（目录自取）', () => {
  beforeEach(() => {
    localStorage.clear()
  })

  afterEach(() => {
    delete (window as unknown as Record<string, unknown>)[BRIDGE_KEY]
  })

  it('无原生桥 → false', async () => {
    expect(await dispatchNativeLiveForRoute()).toBe(false)
  })

  it('有桥 → 立刻派发, 载荷只带 catalog 标志, 不预拉任何数据', async () => {
    const invoke = vi.fn(() => '{"ok":true}')
    installBridge(invoke)

    expect(await dispatchNativeLiveForRoute()).toBe(true)

    expect(invoke).toHaveBeenCalledTimes(1)
    const cfg = JSON.parse(invoke.mock.calls[0]![1] as string) as Record<string, unknown>
    // 壳层零等待：没有任何源/频道数据，播放器自己拉（先拉上次看的源）
    expect(cfg.sources).toEqual([])
    expect(cfg.catalog).toBe(true)
    expect(cfg.isLive).toBe(true)
  })
})
