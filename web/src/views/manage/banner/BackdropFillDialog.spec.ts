import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import BackdropFillDialog from './BackdropFillDialog.vue'

const h = vi.hoisted(() => ({ backdropCandidates: vi.fn() }))
vi.mock('@/api', () => ({ manageApi: { banner: { backdropCandidates: h.backdropCandidates } } }))
vi.mock('@/api/http', () => ({ toast: vi.fn() }))

const CANDS = [
  {
    id: 100, kind: 'tv', title: '现在就出发', year: 2026, backdropPath: '/a.jpg', posterPath: '',
    overview: '户外真人秀', image: 'https://img/w780/a.jpg', thumb: 'https://img/w300/a.jpg'
  },
  {
    id: 200, kind: 'movie', title: '现在就出发 电影版', year: 2024, backdropPath: '/b.jpg', posterPath: '',
    overview: '', image: 'https://img/w780/b.jpg', thumb: 'https://img/w300/b.jpg'
  }
]

describe('BackdropFillDialog 回填横图弹窗（先列 TMDB 候选条目再选）', () => {
  beforeEach(() => {
    h.backdropCandidates.mockReset()
    h.backdropCandidates.mockResolvedValue({ candidates: CANDS })
  })

  it('挂载即按影片名+年份搜候选，列出条目（标题/年份/TMDB id/小图）', async () => {
    const w = mount(BackdropFillDialog, { props: { mid: 155858, name: '现在就出发第4季', year: 2026 } })
    await flushPromises()
    expect(h.backdropCandidates).toHaveBeenCalledWith(155858, '现在就出发第4季', 2026)
    expect(w.text()).toContain('现在就出发')
    expect(w.text()).toContain('TMDB 剧集 #100')
    expect(w.text()).toContain('TMDB 电影 #200')
  })

  it('点候选 → confirm 带选定条目的 tmdbId/tmdbKind（按 id 精确回填）', async () => {
    const w = mount(BackdropFillDialog, { props: { mid: 155858, name: '现在就出发第4季', year: 2026 } })
    await flushPromises()
    await w.findAll('li button')[1]!.trigger('click')
    expect(w.emitted('confirm')![0]).toEqual([
      { tmdbId: 200, tmdbKind: 'movie', keyword: '现在就出发第4季', year: 2026 }
    ])
  })

  it('改搜索词/清年份重搜 → 带上新参数；「按此搜索词自动回填」→ tmdbId=0', async () => {
    const w = mount(BackdropFillDialog, { props: { mid: 1, name: '旧名', year: 2026 } })
    await flushPromises()
    const inputs = w.findAll('input')
    await inputs[0]!.setValue('现在就出发第四季')
    await inputs[1]!.setValue('')
    await w.findAll('button').find((b) => b.text() === '搜索')!.trigger('click')
    await flushPromises()
    expect(h.backdropCandidates).toHaveBeenLastCalledWith(1, '现在就出发第四季', 0)
    await w.findAll('button').find((b) => b.text().includes('自动回填'))!.trigger('click')
    expect(w.emitted('confirm')![0]).toEqual([
      { tmdbId: 0, tmdbKind: '', keyword: '现在就出发第四季', year: 0 }
    ])
  })

  it('搜索行: 宽度落在包裹 div 上（不在 ManageInput 自身上加 w-* / flex-1，否则与自身 w-full 相打 → 输入框被挤扁）', async () => {
    const w = mount(BackdropFillDialog, { props: { mid: 1, name: '片' } })
    await flushPromises()
    const inputs = w.findAll('input')
    expect(inputs[0]!.classes()).toContain('w-full')
    expect(inputs[0]!.classes()).toContain('w-full') // 自身只留 w-full
    expect(inputs[0]!.classes()).not.toContain('flex-1')
    expect(inputs[1]!.classes()).not.toContain('w-[92px]')
    // 包裹层: 关键字 min-w-0 flex-1 / 年份 w-[92px] shrink-0
    expect(inputs[0]!.element.parentElement!.className).toContain('flex-1')
    expect(inputs[1]!.element.parentElement!.className).toContain('w-[92px]')
  })

  it('无候选 → 提示换词；接口报错 → 错误态 + 重试', async () => {
    h.backdropCandidates.mockResolvedValue({ candidates: [] })
    const w = mount(BackdropFillDialog, { props: { mid: 1, name: '片' } })
    await flushPromises()
    expect(w.text()).toContain('没有带横图的候选')

    h.backdropCandidates.mockRejectedValue(new Error('未配置 TMDB API Key'))
    const w2 = mount(BackdropFillDialog, { props: { mid: 1, name: '片' } })
    await flushPromises()
    expect(w2.text()).toContain('未配置 TMDB API Key')
  })
})
