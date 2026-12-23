import { describe, it, expect, beforeEach, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { defineComponent } from 'vue'
import FilmDetailView from './FilmDetailView.vue'
import type {
  CollectSource,
  ManageFilmDetailResp,
  SourceFilmResult,
  SourceSearchHit
} from '@/types/manage'

const h = vi.hoisted(() => ({
  detail: vi.fn(),
  deleteSourceRow: vi.fn(),
  confirm: vi.fn(),
  collectFilm: vi.fn(),
  list: vi.fn(),
  toast: vi.fn(),
  push: vi.fn(),
  back: vi.fn(),
  openManageDialog: vi.fn()
}))

vi.mock('@/api', () => ({
  manageApi: {
    film: {
      detail: h.detail,
      collectFilm: h.collectFilm
    },
    collect: {
      list: h.list
    }
  }
}))
vi.mock('@/api/manage/film', () => ({
  // 与真实实现同构: 单个/数组归一为数组
  normalizeCollectResult: (res: SourceFilmResult | SourceFilmResult[]) =>
    Array.isArray(res) ? res : [res],
  // 与真实实现同构: 有 episodes 说集数, 否则退回影片条数(collected→「部」)
  collectAmountLabel: (r: SourceFilmResult) =>
    r.episodes && r.episodes > 0 ? `${r.episodes} 集` : `${r.collected ?? 0} 部`,
  deleteSourceRow: h.deleteSourceRow
}))
vi.mock('@/composables/useConfirm', () => ({ confirm: h.confirm }))
// 采集弹窗（可改搜索词）：单测里直接返回选择 —— vodId=0 + keyword=片名 = 按词自动采集
vi.mock('@/composables/useManageDialog', () => ({ openManageDialog: h.openManageDialog }))
vi.mock('@/api/http', () => ({ toast: h.toast }))
vi.mock('vue-router', () => ({
  useRoute: () => ({ query: { id: '123' } }),
  useRouter: () => ({ push: h.push, back: h.back })
}))

/** 候选弹框 stub: 断言 visible/candidates props, 并可触发 pick */
const CandidateStub = defineComponent({
  props: {
    visible: { type: Boolean, default: false },
    candidates: { type: Array, default: () => [] },
    sourceName: { type: String, default: '' },
    picking: { type: Boolean, default: false }
  },
  emits: ['pick'],
  template: '<div class="stub-candidate" :data-visible="visible ? \'1\' : \'0\'" />'
})

function source(over: Partial<CollectSource> = {}): CollectSource {
  return {
    id: 'a',
    name: '源A',
    uri: '',
    resultModel: 0,
    grade: 0,
    syncPictures: true,
    collectType: 0,
    state: true,
    interval: 0,
    ...over
  }
}

function detailResp(over: Partial<ManageFilmDetailResp> = {}): ManageFilmDetailResp {
  return {
    movie: {
      mid: 123,
      name: '流浪地球',
      cover: 'c.jpg',
      cName: '科幻',
      year: 2019,
      area: '中国大陆'
    },
    sources: [
      {
        siteId: 'a',
        siteName: '源A别名',
        playFrom: 'p1',
        master: true,
        episodes: [{ episode: '1', link: 'l1' }]
      },
      {
        siteId: 'a',
        siteName: '源A别名',
        playFrom: 'p2',
        master: true,
        episodes: [
          { episode: '1', link: 'l1' },
          { episode: '2', link: 'l2' }
        ]
      },
      {
        siteId: 'z',
        siteName: '已删源',
        playFrom: 'p',
        master: false,
        episodes: [{ episode: '1', link: 'l' }]
      }
    ],
    ...over
  }
}

async function mountView() {
  const w = mount(FilmDetailView, {
    global: {
      plugins: [createPinia()],
      stubs: { SourceCandidateDialog: CandidateStub, Teleport: true }
    }
  })
  await flushPromises()
  return w
}

function rowByName(w: ReturnType<typeof mount>, name: string) {
  const row = w.findAll('div').find((d) => d.classes().includes('border') && d.text().includes(name))
  expect(row, `应存在名为 ${name} 的源行`).toBeTruthy()
  return row!
}

describe('FilmDetailView 影片详情', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    h.detail.mockResolvedValue(detailResp())
    h.list.mockResolvedValue([
      source({ id: 'a', name: '源A', grade: 0 }),
      source({ id: 'b', name: '源B', grade: 1 }),
      source({ id: 'c', name: '源C', grade: 1, state: false })
    ])
    h.collectFilm.mockResolvedValue({ sourceId: 'b', sourceName: '源B', master: false, collected: 0 })
    h.openManageDialog.mockResolvedValue({ vodId: 0, keyword: '流浪地球' })
  })

  it('mergedSources 按 siteId 聚合集数 + 未采集源 + 已删源回退', async () => {
    const w = await mountView()
    // 源A: 详情里两条 playFrom(1集+2集) 聚合成 3 集, 主站
    const rowA = rowByName(w, '源A')
    expect(rowA.text()).toContain('3 集')
    expect(rowA.text()).toContain('主站')
    // 源B: 在源列表但未采集
    const rowB = rowByName(w, '源B')
    expect(rowB.text()).toContain('未采集')
    // 源C: 停用源标识
    const rowC = rowByName(w, '源C')
    expect(rowC.text()).toContain('已停用')
    // 源Z: 详情有、源列表已无 → 回退保留
    expect(rowByName(w, '已删源').text()).toContain('1 集')
  })

  it('采集源列表加载失败 → 提示 + 重试(不静默吞掉"按源补采"入口)', async () => {
    h.list.mockRejectedValue(new Error('源列表炸了'))
    const w = await mountView()
    expect(w.text()).toContain('采集源列表加载失败')
    expect(w.text()).toContain('源列表炸了')
    // 详情里已有的源仍在
    expect(rowByName(w, '已删源').text()).toContain('1 集')
    // 重试成功
    h.list.mockResolvedValue([source({ id: 'b', name: '源B', grade: 1 })])
    await w.findAll('button').find((b) => b.text().includes('重试'))!.trigger('click')
    await flushPromises()
    expect(rowByName(w, '源B').exists()).toBe(true)
  })

  it('单源采集四态 ①失败(error) → toast 采集失败, 无「操作成功」双响', async () => {
    const w = await mountView()
    h.collectFilm.mockResolvedValue({ sourceId: 'b', sourceName: '源B', master: false, collected: 0, error: '上游 403' })
    await rowByName(w, '源B').find('button').trigger('click')
    await flushPromises()
    expect(h.openManageDialog).toHaveBeenCalledTimes(1)
    expect(h.collectFilm).toHaveBeenCalledWith({ sourceId: 'b', mid: 123, keyword: '流浪地球' }, { silent: true })
    expect(h.toast).toHaveBeenCalledWith('error', '源B 采集失败: 上游 403')
    expect(h.toast).not.toHaveBeenCalledWith('success', expect.stringContaining('完成'))
  })

  it('单源采集四态 ②collected>0 → toast 完成 + 重载详情', async () => {
    const w = await mountView()
    h.collectFilm.mockResolvedValue({ sourceId: 'b', sourceName: '源B', master: false, collected: 1, episodes: 12 })
    await rowByName(w, '源B').find('button').trigger('click')
    await flushPromises()
    expect(h.toast).toHaveBeenCalledWith('success', '源B 采集完成, 入库 12 集')
    expect(h.detail).toHaveBeenCalledTimes(2)
  })

  it('单源采集四态 ③candidates → 弹出候选框; ④空结果 → 未搜到此片', async () => {
    const hit = { sourceVodId: 7, name: '流浪地球', year: 2019, typeName: '', remarks: '', cover: '', episodes: 1 }
    const w = await mountView()
    h.collectFilm.mockResolvedValue({
      sourceId: 'b', sourceName: '源B', master: false, collected: 0, candidates: [hit]
    })
    await rowByName(w, '源B').find('button').trigger('click')
    await flushPromises()
    const dlg = w.findComponent(CandidateStub)
    expect(dlg.props('visible')).toBe(true)
    expect(dlg.props('candidates')).toEqual([hit])
    expect(dlg.props('sourceName')).toBe('源B')

    // ④ 空结果
    h.collectFilm.mockResolvedValue({ sourceId: 'b', sourceName: '源B', master: false, collected: 0 })
    await rowByName(w, '源B').find('button').trigger('click')
    await flushPromises()
    expect(h.toast).toHaveBeenCalledWith('error', '源B 未搜到此片')
  })

  it('候选弹框选定版本 → 精确采集成功 → 关弹框 + 重载', async () => {
    const hit: SourceSearchHit = { sourceVodId: 7, name: '流浪地球', year: 2019, typeName: '', remarks: '', cover: '', episodes: 1 }
    const w = await mountView()
    h.collectFilm.mockResolvedValue({
      sourceId: 'b', sourceName: '源B', master: false, collected: 0, candidates: [hit]
    })
    await rowByName(w, '源B').find('button').trigger('click')
    await flushPromises()
    // 用户选定候选 → 精确采集成功
    // 后端没回 episodes(旧/未知) → 退回影片条数, 单位「部」而不是「集」
    h.collectFilm.mockResolvedValue({ sourceId: 'b', sourceName: '源B', master: false, collected: 3 })
    w.findComponent(CandidateStub).vm.$emit('pick', hit)
    await flushPromises()
    expect(h.collectFilm).toHaveBeenLastCalledWith({ sourceId: 'b', vodId: 7 }, { silent: true })
    expect(w.findComponent(CandidateStub).props('visible')).toBe(false)
    expect(h.toast).toHaveBeenCalledWith('success', '源B 采集完成, 入库 3 部')
    expect(h.detail).toHaveBeenCalledTimes(2)
  })

  it('软删影片: 显示回收站标签, 公开跳转按钮禁用', async () => {
    h.detail.mockResolvedValue(detailResp({ movie: { ...(detailResp().movie), deletedAt: 1767000000000 } }))
    const w = await mountView()
    expect(w.text()).toContain('回收站')
    const gotoDetail = w.findAll('button').find((b) => b.text().includes('去详情页'))!
    expect((gotoDetail.element as HTMLButtonElement).disabled).toBe(true)
    const gotoPlay = w.findAll('button').find((b) => b.text().includes('去播放页'))!
    expect((gotoPlay.element as HTMLButtonElement).disabled).toBe(true)
    expect(gotoDetail.attributes('title')).toContain('回收站')
  })

  it('在架影片: 跳转按钮可用', async () => {
    const w = await mountView()
    const gotoDetail = w.findAll('button').find((b) => b.text().includes('去详情页'))!
    expect((gotoDetail.element as HTMLButtonElement).disabled).toBe(false)
    expect(w.text()).not.toContain('回收站')
  })

  it('采集并发拦截: 采集中再点其它源不重复发请求(写操作统一 useAsyncAction busy)', async () => {
    let resolveB!: (v: SourceFilmResult) => void
    h.collectFilm.mockImplementationOnce(
      () => new Promise<SourceFilmResult>((r) => (resolveB = r))
    )
    const w = await mountView()
    // 点源B(挂起中)
    await rowByName(w, '源B').find('button').trigger('click')
    await flushPromises()
    expect(h.collectFilm).toHaveBeenCalledTimes(1)
    // 挂起期间点源A → 被 busy 拦截, 不发第二个请求
    await rowByName(w, '源A').find('button').trigger('click')
    await flushPromises()
    expect(h.collectFilm).toHaveBeenCalledTimes(1)
    resolveB({ sourceId: 'b', sourceName: '源B', master: false, collected: 0 })
    await flushPromises()
    // 释放后可再次发起
    await rowByName(w, '源A').find('button').trigger('click')
    await flushPromises()
    expect(h.collectFilm).toHaveBeenCalledTimes(2)
  })

  // ---- 重复源行（同一 站点+线路 多行）----
  //
  // 背景：源表唯一键含 match_key，上游改片名会插新行、旧行留痕，两条共享
  // (站点, playFrom)。装配只采纳一条，被丢弃的那条以前在后台完全不可见。

  /** 构造一个「lz 有两条源行」的详情响应 */
  function dupResp() {
    return detailResp({
      sources: [
        {
          siteId: 'src_lz',
          siteName: 'lz',
          playFrom: 'lzm3u8',
          master: true,
          episodes: [{ episode: 'e', link: 'u' }],
          rows: [
            {
              rowId: 1995900,
              matchKey: 'namekey',
              dupCopy: 0,
              sourceVodId: 155858,
              episodeCount: 92,
              updatedAt: 1765000000000,
              chosen: true
            },
            {
              rowId: 1909192,
              matchKey: 'oldkey',
              dupCopy: 1,
              sourceVodId: 155858,
              episodeCount: 2,
              updatedAt: 1764000000000,
              chosen: false
            }
          ]
        }
      ]
    })
  }

  it('多行源: 显示「重复源行」角标, 展开后列出每条(当前生效/未采纳)', async () => {
    h.detail.mockResolvedValue(dupResp())
    const w = await mountView()
    expect(w.text()).toContain('重复源行 2')
    // 默认收起：明细里的「未采用」不应出现
    expect(w.text()).not.toContain('未采用')
    const toggle = w.findAll('button').find((b) => b.text().includes('查看明细'))
    expect(toggle).toBeTruthy()
    await toggle!.trigger('click')
    await flushPromises()
    const t = w.text()
    expect(t).toContain('当前生效')
    expect(t).toContain('未采纳')
    expect(t).toContain('92 集')
    expect(t).toContain('2 集')
    expect(t).toContain('key=oldkey')
  })

  it('单行源: 不显示重复角标/明细入口', async () => {
    const w = await mountView()
    expect(w.text()).not.toContain('重复源行')
    expect(w.findAll('button').some((b) => b.text().includes('查看明细'))).toBe(false)
  })

  it('删未采纳行: 确认后调 deleteSourceRow 并重新拉详情', async () => {
    h.detail.mockResolvedValue(dupResp())
    h.confirm.mockResolvedValue(true)
    h.deleteSourceRow.mockResolvedValue(undefined)
    const w = await mountView()
    await w.findAll('button').find((b) => b.text().includes('查看明细'))!.trigger('click')
    await flushPromises()
    // 组内两条都能删（择优只是算法判断，采纳行也允许删）
    const del = w.findAll('button').filter((b) => b.text().trim() === '删除')
    expect(del).toHaveLength(2)
    // 第 0 条是「当前生效」那条；这里点它验证「采纳行也可删」的路径
    await del[0].trigger('click')
    await flushPromises()
    expect(h.confirm).toHaveBeenCalledTimes(1)
    expect(h.deleteSourceRow).toHaveBeenCalledWith('123', 1995900)
    // 删生效行时确认框必须点明「这是前台正在用的」+ 剩余接管那条的集数
    const dlg = h.confirm.mock.calls[0]![0] as { title: string; desc: string }
    expect(dlg.title).toContain('当前生效')
    expect(dlg.desc).toContain('这条是当前前台正在用的')
    expect(dlg.desc).toContain('2 集')
    // 删除后重新加载（detail 初载 1 次 + 删除后 1 次）
    expect(h.detail).toHaveBeenCalledTimes(2)
  })

  it('删未采纳行: 确认框文案是「前台不受影响」口径', async () => {
    h.detail.mockResolvedValue(dupResp())
    h.confirm.mockResolvedValue(true)
    h.deleteSourceRow.mockResolvedValue(undefined)
    const w = await mountView()
    await w.findAll('button').find((b) => b.text().includes('查看明细'))!.trigger('click')
    await flushPromises()
    // 第 1 条是「未采纳」那条
    await w.findAll('button').filter((b) => b.text().trim() === '删除')[1].trigger('click')
    await flushPromises()
    expect(h.deleteSourceRow).toHaveBeenCalledWith('123', 1909192)
    const dlg = h.confirm.mock.calls[0]![0] as { title: string; desc: string }
    expect(dlg.title).not.toContain('当前生效')
    expect(dlg.desc).toContain('前台不受影响')
  })

  it('删未采纳行: 确认框取消则不发请求', async () => {
    h.detail.mockResolvedValue(dupResp())
    h.confirm.mockResolvedValue(false)
    const w = await mountView()
    await w.findAll('button').find((b) => b.text().includes('查看明细'))!.trigger('click')
    await flushPromises()
    await w.findAll('button').filter((b) => b.text().trim() === '删除')[0].trigger('click')
    await flushPromises()
    expect(h.deleteSourceRow).not.toHaveBeenCalled()
  })
})

describe('FilmDetailView 评分 / 豆瓣 ID / TMDB ID 展示', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    h.detail.mockResolvedValue(detailResp({
      movie: { ...detailResp().movie, dbScore: 8.0, dbId: 123456, tmdbId: 98765, tmdbKind: 'tv' }
    }))
    h.list.mockResolvedValue([])
  })

  it('显示评分、豆瓣 ID 外链、TMDB ID 外链（kind=tv 走 /tv/）', async () => {
    const w = await mountView()
    const t = w.text()
    expect(t).toContain('评分：')
    expect(t).toContain('8.0')
    expect(w.find('a[href="https://movie.douban.com/subject/123456/"]').exists()).toBe(true)
    expect(w.find('a[href="https://www.themoviedb.org/tv/98765"]').exists()).toBe(true)
  })

  it('没有 id 时显示 —（不渲染外链）', async () => {
    h.detail.mockResolvedValue(detailResp())
    const w = await mountView()
    expect(w.find('a[href^="https://movie.douban.com/"]').exists()).toBe(false)
    expect(w.find('a[href^="https://www.themoviedb.org/"]').exists()).toBe(false)
  })

  it('简介是 HTML 时按纯文本显示（不把 <p> 标签原样渲染出来）', async () => {
    h.detail.mockResolvedValue(detailResp({
      movie: { ...detailResp().movie, content: '<p>出发团再度开启全球快乐野游&amp;更多</p>' }
    }))
    const w = await mountView()
    const t = w.text()
    expect(t).toContain('出发团再度开启全球快乐野游&更多')
    expect(t).not.toContain('<p>')
  })
})
