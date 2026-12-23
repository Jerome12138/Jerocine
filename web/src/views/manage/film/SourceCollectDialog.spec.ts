import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import SourceCollectDialog from './SourceCollectDialog.vue'

const h = vi.hoisted(() => ({ searchSources: vi.fn() }))
vi.mock('@/api', () => ({ manageApi: { film: { searchSources: h.searchSources } } }))
vi.mock('@/api/http', () => ({ toast: vi.fn() }))

const HITS = [
  { sourceVodId: 7, name: '现在就出发第四季', year: 2026, typeName: '综艺', remarks: '更新至12期', cover: '', episodes: 101 },
  { sourceVodId: 8, name: '现在就出发第4季', year: 2026, typeName: '综艺', remarks: '', cover: '', episodes: 90 }
]

describe('SourceCollectDialog 按源采集弹窗（可改搜索词）', () => {
  beforeEach(() => {
    h.searchSources.mockReset()
    h.searchSources.mockResolvedValue([{ sourceId: 'src_lz', sourceName: '量子', master: true, collected: 0, hits: HITS }])
  })

  it('挂载即用默认搜索词搜（sourceId 限定单源），列出候选', async () => {
    const w = mount(SourceCollectDialog, { props: { sourceId: 'src_lz', sourceName: '量子', keyword: '现在就出发第4季' } })
    await flushPromises()
    expect(h.searchSources).toHaveBeenCalledWith('现在就出发第4季', ['src_lz'])
    expect(w.text()).toContain('现在就出发第四季')
    expect(w.text()).toContain('#7')
  })

  it('点候选 → confirm { vodId, keyword }（精确采该版本）', async () => {
    const w = mount(SourceCollectDialog, { props: { sourceId: 'src_lz', sourceName: '量子', keyword: 'x' } })
    await flushPromises()
    await w.findAll('li button')[0]!.trigger('click')
    expect(w.emitted('confirm')![0]).toEqual([{ vodId: 7, keyword: 'x' }])
  })

  it('改词重搜 → 新词进请求；「按此搜索词自动采集」→ confirm { vodId: 0, keyword }', async () => {
    const w = mount(SourceCollectDialog, { props: { sourceId: 'src_lz', sourceName: '量子', keyword: '旧词' } })
    await flushPromises()
    await w.find('input').setValue('现在就出发第四季')
    await w.findAll('button').find((b) => b.text().includes('搜索'))!.trigger('click')
    await flushPromises()
    expect(h.searchSources).toHaveBeenLastCalledWith('现在就出发第四季', ['src_lz'])
    await w.findAll('button').find((b) => b.text().includes('自动采集'))!.trigger('click')
    expect(w.emitted('confirm')![0]).toEqual([{ vodId: 0, keyword: '现在就出发第四季' }])
  })

  it('有记录的源 vod id → 顶部「按记录 ID 重采」按钮直接 confirm 该 vodId（不用按名搜）', async () => {
    const w = mount(SourceCollectDialog, {
      props: { sourceId: 'src_lz', sourceName: '量子', keyword: '现在就出发第4季', sourceVodId: 155858 }
    })
    await flushPromises()
    expect(w.text()).toContain('#155858')
    await w.findAll('button').find((b) => b.text().includes('按记录 ID 重采'))!.trigger('click')
    expect(w.emitted('confirm')![0]).toEqual([{ vodId: 155858, keyword: '现在就出发第4季' }])
  })

  it('没有记录 id（0）时不出「按记录 ID 重采」按钮', async () => {
    const w = mount(SourceCollectDialog, { props: { sourceId: 'src_lz', sourceName: '量子', keyword: 'x' } })
    await flushPromises()
    expect(w.findAll('button').some((b) => b.text().includes('按记录 ID 重采'))).toBe(false)
  })

  it('无候选 → 提示换词', async () => {
    h.searchSources.mockResolvedValue([{ sourceId: 's', sourceName: 's', master: false, collected: 0, hits: [] }])
    const w = mount(SourceCollectDialog, { props: { sourceId: 's', sourceName: 's', keyword: '不存在' } })
    await flushPromises()
    expect(w.text()).toContain('没有候选')
  })
})
