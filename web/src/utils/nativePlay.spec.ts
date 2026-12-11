import { describe, it, expect, beforeEach, vi } from 'vitest'
import type { FilmDetail } from '@/types/film'

const h = vi.hoisted(() => ({
  playPlaylist: vi.fn(),
  record: vi.fn()
}))

vi.mock('@/utils/jerocineNative', () => ({
  jerocine: { playPlaylist: h.playPlaylist, playVideo: vi.fn() }
}))
vi.mock('@/stores/history', () => ({
  useHistoryStore: () => ({ record: h.record })
}))

import { dispatchNativePlaylist } from './nativePlay'
import { useSkipSettings } from '@/composables/useSkipSettings'

function detail(cName: string): FilmDetail {
  return {
    mid: 123,
    name: '某片',
    cover: 'c.jpg',
    cid: 1,
    pid: 1,
    cName,
    subTitle: '',
    actor: '',
    director: '',
    area: '',
    language: '',
    year: 2026,
    remarks: '',
    content: '',
    dbScore: 0,
    state: '',
    sources: [
      { id: 'a', name: 'A', episodes: [{ episode: '第1集', link: 'http://x/1.m3u8' }] }
    ]
  } as unknown as FilmDetail
}

function sentSkip(): { intro: number; outro: number } {
  const cfg = h.playPlaylist.mock.calls[0][0] as { skipIntroSec: number; skipOutroSec: number }
  return { intro: cfg.skipIntroSec, outro: cfg.skipOutroSec }
}

/**
 * 2026-12-11 审查缺陷：原生派发原先用 `useSkipSettings().get(id)`（旧 API，无分类），
 * 且直接把 intro/outro 传给端侧 —— 端侧契约只有秒数、没有 enabled 字段，
 * 于是「电影」这类默认不该跳的分类照样跳片头，与 web 播放器行为不一致。
 */
describe('dispatchNativePlaylist 跳片按分类', () => {
  beforeEach(() => {
    localStorage.clear()
    h.playPlaylist.mockReset()
    h.record.mockReset()
  })

  it('剧集：默认开启，传 90/60', () => {
    expect(dispatchNativePlaylist(detail('国产剧'), 'a', 0)).toBe(true)
    expect(sentSkip()).toEqual({ intro: 90, outro: 60 })
  })

  it('电影：默认关闭 ⇒ 必须传 0/0（端侧只认秒数，不能只靠 enabled）', () => {
    expect(dispatchNativePlaylist(detail('电影片'), 'a', 0)).toBe(true)
    expect(sentSkip()).toEqual({ intro: 0, outro: 0 })
  })

  it('综艺 / 动漫同样不默认跳', () => {
    for (const c of ['大陆综艺', '国产动漫', 'AI漫剧', '纪录片']) {
      h.playPlaylist.mockReset()
      dispatchNativePlaylist(detail(c), 'a', 0)
      expect(sentSkip(), c).toEqual({ intro: 0, outro: 0 })
    }
  })

  it('用户对电影单独开了跳片 ⇒ 按该片配置传秒数', () => {
    useSkipSettings().save(123, { intro: 30, outro: 15, enabled: true })
    expect(dispatchNativePlaylist(detail('电影片'), 'a', 0)).toBe(true)
    expect(sentSkip()).toEqual({ intro: 30, outro: 15 })
  })

  it('用户对剧集单独关了跳片 ⇒ 传 0/0（覆盖分类默认）', () => {
    useSkipSettings().save(123, { intro: 90, outro: 60, enabled: false })
    expect(dispatchNativePlaylist(detail('国产剧'), 'a', 0)).toBe(true)
    expect(sentSkip()).toEqual({ intro: 0, outro: 0 })
  })
})
