import { describe, it, expect, vi, beforeEach } from 'vitest'
import type { SourceFilmResult } from '@/types/manage'

const h = vi.hoisted(() => ({ toast: vi.fn() }))
vi.mock('../http', () => ({ http: { post: vi.fn(), get: vi.fn(), delete: vi.fn() }, toast: h.toast }))

import { collectAmountLabel, reportCollectResults } from './film'

const res = (over: Partial<SourceFilmResult>): SourceFilmResult => ({
  sourceId: 'a',
  sourceName: '源A',
  master: false,
  collected: 0,
  ...over
})

describe('采集结果文案（collected 是影片条数，不是集数）', () => {
  beforeEach(() => {
    h.toast.mockReset()
  })

  it('collectAmountLabel: 有 episodes → 说集数；没有 → 退回影片条数（单位「部」）', () => {
    expect(collectAmountLabel(res({ collected: 1, episodes: 101 }))).toBe('101 集')
    expect(collectAmountLabel(res({ collected: 1 }))).toBe('1 部')
    expect(collectAmountLabel(res({ collected: 1, episodes: 0 }))).toBe('1 部')
  })

  it('reportCollectResults: 单源单片 1 部 101 集 → 「共入库 101 集（源A 101 集）」（不再是「共入库 1 集」）', () => {
    reportCollectResults([res({ collected: 1, episodes: 101 })])
    expect(h.toast).toHaveBeenCalledWith('success', '采集完成, 共入库 101 集（源A 101 集）')
  })

  it('reportCollectResults: 多源按集数合计；都没 episodes 时才用「部」', () => {
    reportCollectResults([res({ collected: 1, episodes: 30 }), res({ sourceName: '源B', collected: 1, episodes: 20 })])
    expect(h.toast).toHaveBeenCalledWith('success', '采集完成, 共入库 50 集（源A 30 集、源B 20 集）')

    h.toast.mockReset()
    reportCollectResults([res({ collected: 2 })])
    expect(h.toast).toHaveBeenCalledWith('success', '采集完成, 共入库 2 部（源A 2 部）')
  })
})
