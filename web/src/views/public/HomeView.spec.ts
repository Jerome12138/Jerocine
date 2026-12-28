import { describe, it, expect, beforeEach, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import HomeView from './HomeView.vue'
import { getLiveSources } from '@/api/live'

/**
 * 首页行内子分类 tab（2026-12-28 用户）：
 * 标题右边加子分类名称（热门榜单行 = 一级分类，分类行 = 该分类的 children），
 * 点击后该行列表换成对应数据；懒加载（点后才请求）+ loading 骨架。
 */
vi.mock('@/api', () => ({ filmApi: { getHome: vi.fn(), getBanners: vi.fn(), getFilms: vi.fn() } }))
vi.mock('@/api/live', () => ({ getLiveSources: vi.fn() }))
import * as api from '@/api'
const filmApi = api.filmApi as unknown as {
  getHome: ReturnType<typeof vi.fn>
  getBanners: ReturnType<typeof vi.fn>
  getFilms: ReturnType<typeof vi.fn>
}

const router = createRouter({
  history: createMemoryHistory(),
  routes: [{ path: '/:pathMatch(.*)*', component: { template: '<div />' } }]
})

const card = (mid: number, name = `片${mid}`) =>
  ({ mid, name, cover: '', cid: 1, pid: 1, cName: '', subTitle: '', area: '', year: 2026 }) as never

const HOME = {
  categories: [
    { id: 1, pid: 0, name: '电影', children: [{ id: 11, pid: 1, name: '动作片' }, { id: 12, pid: 1, name: '喜剧片' }] },
    { id: 2, pid: 0, name: '电视剧', children: [] }
  ],
  hot: [card(1, '热门一'), card(2, '热门二')],
  rows: [
    { nav: { id: 1, pid: 0, name: '电影' }, hot: [card(10, '电影热一')], latest: [] },
    { nav: { id: 2, pid: 0, name: '电视剧' }, hot: [card(20, '剧热一')], latest: [] }
  ]
}

async function mountHome() {
  await router.push('/index')
  await router.isReady()
  const w = mount(HomeView, { global: { plugins: [router] } })
  await flushPromises()
  return w
}

beforeEach(() => {
  setActivePinia(createPinia())
  vi.clearAllMocks()
  vi.mocked(filmApi.getHome).mockResolvedValue(HOME as never)
  vi.mocked(filmApi.getBanners).mockResolvedValue([] as never)
  vi.mocked(getLiveSources).mockResolvedValue({ sources: [] } as never)
})

describe('HomeView 行内子分类 tab', () => {
  it('热门榜单行 tab = 全部 + 一级分类；分类行 tab = 全部 + 该分类 children；无 children 的行没有 tab', async () => {
    const w = await mountHome()
    const rows = w.findAll('.jc-film-row')
    // 第 1 行 = 热门榜单（🔥 热门榜单），第 2 行 = 电影，第 3 行 = 电视剧
    expect(rows[0]!.findAll('.jc-film-row__tab').map((t) => t.text())).toEqual(['全部', '电影', '电视剧'])
    expect(rows[1]!.findAll('.jc-film-row__tab').map((t) => t.text())).toEqual(['全部', '动作片', '喜剧片'])
    expect(rows[2]!.find('.jc-film-row__tabs').exists()).toBe(false)
  })

  it('首屏不预拉子分类数据（懒加载）', async () => {
    await mountHome()
    expect(filmApi.getFilms).not.toHaveBeenCalled()
  })

  it('点分类行的子分类 tab → getFilms(pid, category, sort=hot, size=14)，完成后该行换成对应影片', async () => {
    vi.mocked(filmApi.getFilms).mockResolvedValue({
      list: [card(101, '动作片一')],
      page: { current: 1, size: 14, total: 1, pageCount: 1 }
    } as never)
    const w = await mountHome()
    const row = w.findAll('.jc-film-row')[1]!
    const tab = row.findAll('.jc-film-row__tab').find((t) => t.text() === '动作片')!
    await tab.trigger('click')
    await flushPromises()

    expect(filmApi.getFilms).toHaveBeenCalledWith({ pid: 1, category: 11, sort: 'hot', size: 14 })
    expect(tab.classes()).toContain('jc-film-row__tab--active')
    expect(row.text()).toContain('动作片一')
    expect(row.text()).not.toContain('电影热一')
  })

  it('点热门榜单行的分类 tab → getFilms(pid=该分类, 不带 category)', async () => {
    vi.mocked(filmApi.getFilms).mockResolvedValue({
      list: [card(201, '电视剧热一')],
      page: { current: 1, size: 14, total: 1, pageCount: 1 }
    } as never)
    const w = await mountHome()
    const row = w.findAll('.jc-film-row')[0]!
    const tab = row.findAll('.jc-film-row__tab').find((t) => t.text() === '电视剧')!
    await tab.trigger('click')
    await flushPromises()

    const arg = vi.mocked(filmApi.getFilms).mock.calls[0]?.[0]
    expect(arg).toMatchObject({ pid: 2, sort: 'hot', size: 14 })
    expect(arg?.category).toBeUndefined()
    expect(row.text()).toContain('电视剧热一')
  })

  it('点「全部」→ 不发请求，回到该行默认数据', async () => {
    vi.mocked(filmApi.getFilms).mockResolvedValue({
      list: [card(101, '动作片一')],
      page: { current: 1, size: 14, total: 1, pageCount: 1 }
    } as never)
    const w = await mountHome()
    const row = w.findAll('.jc-film-row')[1]!
    await row.findAll('.jc-film-row__tab').find((t) => t.text() === '动作片')!.trigger('click')
    await flushPromises()
    await row.findAll('.jc-film-row__tab').find((t) => t.text() === '全部')!.trigger('click')
    await flushPromises()
    expect(filmApi.getFilms).toHaveBeenCalledTimes(1)
    expect(row.text()).toContain('电影热一')
  })

  it('tab 加载期间显示 loading 骨架，完成后换成影片卡', async () => {
    let resolve!: (v: unknown) => void
    vi.mocked(filmApi.getFilms).mockReturnValue(
      new Promise((r) => (resolve = r)) as never
    )
    const w = await mountHome()
    const row = w.findAll('.jc-film-row')[1]!
    await row.findAll('.jc-film-row__tab').find((t) => t.text() === '动作片')!.trigger('click')
    await flushPromises()
    // 加载中：行内是骨架卡（无影片卡）
    expect(row.findAll('.jc-film-row__item .jc-skeleton-wrap').length).toBeGreaterThan(0)
    expect(row.text()).not.toContain('电影热一')

    resolve({ list: [card(101, '动作片一')], page: { current: 1, size: 14, total: 1, pageCount: 1 } })
    await flushPromises()
    expect(row.findAll('.jc-film-row__item .jc-skeleton-wrap').length).toBe(0)
    expect(row.text()).toContain('动作片一')
  })
})
