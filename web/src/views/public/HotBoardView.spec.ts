import { describe, it, expect, beforeEach, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import HotBoardView from './HotBoardView.vue'
import FilmFilterBar, { type FilterGroup } from '@/components/film/FilmFilterBar.vue'
import * as filmApi from '@/api/film'

vi.mock('@/api/film', () => ({
  getHotBoard: vi.fn(),
  getHotBoardFilters: vi.fn(),
  // nav store.ensureLoaded 动态 import 用到, 空分类即可
  getCategories: vi.fn().mockResolvedValue([])
}))

const router = createRouter({
  history: createMemoryHistory(),
  routes: [{ path: '/hotBoard', name: 'hot-board', component: HotBoardView }]
})

function pageResp(list: unknown[], total = list.length) {
  return {
    list,
    page: { size: 49, current: 1, pageCount: Math.max(1, Math.ceil(total / 49)), total }
  }
}

// 上一个用例挂载的实例若还活着, router.push 会让它按新 query 再跑一轮 load(),
// 反过来把全局 activePinia 切回旧 pinia → 下一个用例的 navStore 拿到脏数据。每例前卸载清干净。
let mounted: ReturnType<typeof mount> | null = null

async function mountView(path = '/hotBoard') {
  await router.push(path)
  await router.isReady()
  const w = mount(HotBoardView, { global: { plugins: [router] } })
  mounted = w
  await flushPromises()
  return w
}

describe('HotBoardView', () => {
  beforeEach(() => {
    mounted?.unmount()
    mounted = null
    setActivePinia(createPinia())
    vi.mocked(filmApi.getHotBoard).mockResolvedValue(
      pageResp([
        { mid: 1, name: '甲', picture: 'http://x/a.jpg', year: '2026', area: '中国大陆', hotRank: 1, hotBoard: '热门电影' },
        { mid: 2, name: '乙', picture: 'http://x/b.jpg', year: '2025', area: '美国', hotRank: 2, hotBoard: '热门电影' }
      ], 2) as never
    )
    vi.mocked(filmApi.getHotBoardFilters).mockResolvedValue({
      boards: [
        { value: 'movie_hot_gaia', label: '热门电影' },
        { value: 'tv_hot', label: '热门剧集' }
      ],
      years: [2026, 2025],
      areas: ['中国大陆', '美国'],
      languages: ['国语']
    } as never)
  })

  it('初始(全部榜单) → 按热度 hot 请求, board 空 / page1 / size49', async () => {
    await mountView()
    const firstArg = vi.mocked(filmApi.getHotBoard).mock.calls[0]?.[0]
    expect(firstArg).toMatchObject({
      board: '',
      sort: 'hot',
      page: 1,
      size: 49
    })
  })

  it('选具体榜单 → 联动 sort=rank, board 为该榜, 页码重置 1', async () => {
    const w = await mountView()
    vi.mocked(filmApi.getHotBoard).mockClear()
    w.findComponent(FilmFilterBar).vm.$emit('change', {
      key: 'Board',
      value: 'movie_hot_gaia'
    })
    await flushPromises()
    const arg = vi.mocked(filmApi.getHotBoard).mock.calls.at(-1)?.[0]
    expect(arg).toMatchObject({
      board: 'movie_hot_gaia',
      sort: 'rank',
      page: 1
    })
  })

  it('回到全部榜单 → sort 回到 hot', async () => {
    const w = await mountView()
    const bar = w.findComponent(FilmFilterBar)
    bar.vm.$emit('change', { key: 'Board', value: 'movie_hot_gaia' })
    await flushPromises()
    bar.vm.$emit('change', { key: 'Board', value: '' })
    await flushPromises()
    const arg = vi.mocked(filmApi.getHotBoard).mock.calls.at(-1)?.[0]
    expect(arg).toMatchObject({ board: '', sort: 'hot', page: 1 })
  })

  it('切换任意筛选 → 页码重置 1', async () => {
    const w = await mountView()
    w.findComponent(FilmFilterBar).vm.$emit('change', {
      key: 'Area',
      value: '中国大陆'
    })
    await flushPromises()
    const arg = vi.mocked(filmApi.getHotBoard).mock.calls.at(-1)?.[0]
    expect(arg).toMatchObject({ area: '中国大陆', page: 1 })
  })

  it('空列表 → 渲染空态', async () => {
    vi.mocked(filmApi.getHotBoard).mockResolvedValue(pageResp([], 0) as never)
    const w = await mountView()
    expect(w.findComponent({ name: 'BaseEmpty' }).exists()).toBe(true)
  })

  it('分类筛选只列在榜有数据的分类(pids) —— 空分类/不在榜分类不出现', async () => {
    vi.mocked(filmApi.getCategories).mockResolvedValue([
      { id: 1, pid: 0, name: '电影片', children: [] },
      { id: 41, pid: 0, name: '演员', children: [] },
      { id: 46, pid: 0, name: '短剧', children: [] }
    ] as never)
    vi.mocked(filmApi.getHotBoardFilters).mockResolvedValue({
      boards: [{ value: 'movie_hot_gaia', label: '热门电影' }],
      years: [2026],
      areas: ['中国大陆'],
      languages: ['国语'],
      pids: [1, 46]
    } as never)
    const w = await mountView()
    const groups = w.findComponent(FilmFilterBar).props('groups') as FilterGroup[]
    const pidGroup = groups.find((g) => g.key === 'Pid')!
    expect(pidGroup.options.map((o) => o.label)).toEqual(['全部', '电影片', '短剧'])
  })

  it('filters 没带 pids(老后端/旧缓存) → 不裁剪, 列全部 nav 一级分类', async () => {
    vi.mocked(filmApi.getCategories).mockResolvedValue([
      { id: 1, pid: 0, name: '电影片', children: [] },
      { id: 41, pid: 0, name: '演员', children: [] }
    ] as never)
    const w = await mountView()
    const groups = w.findComponent(FilmFilterBar).props('groups') as FilterGroup[]
    const pidGroup = groups.find((g) => g.key === 'Pid')!
    expect(pidGroup.options.map((o) => o.label)).toEqual(['全部', '电影片', '演员'])
  })

  it('URL 里已选的分类不在 pids 内 → 仍保留该选项(不静默丢选中)', async () => {
    vi.mocked(filmApi.getCategories).mockResolvedValue([
      { id: 41, pid: 0, name: '演员', children: [] }
    ] as never)
    vi.mocked(filmApi.getHotBoardFilters).mockResolvedValue({
      boards: [],
      years: [],
      areas: [],
      languages: [],
      pids: [1]
    } as never)
    const w = await mountView('/hotBoard?Pid=41')
    const groups = w.findComponent(FilmFilterBar).props('groups') as FilterGroup[]
    const pidGroup = groups.find((g) => g.key === 'Pid')!
    expect(pidGroup.options.map((o) => o.label)).toEqual(['全部', '演员'])
    expect(pidGroup.current).toBe('41')
  })
})
