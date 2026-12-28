import { http } from './http'
import { swrGet } from '@/utils/swrCache'
import type { Paginated } from '@/types/api'
import type {
  Card,
  ClassifyData,
  FilmDetailResp,
  FilmsQuery,
  Filters,
  HomeBanner,
  HomeData,
  HotBoardFilters,
  HotBoardQuery,
  NavCategory,
  PlayInfo,
  DanmuAggregateResp,
} from '@/types/film'

/** GET /home 首页聚合(SWR: 首屏最重, 切回直接复用 + 后台静默刷新) */
export const getHome = (): Promise<HomeData> =>
  swrGet('home', (silent) => http.get<unknown, HomeData>('/home', { silent }))

/** GET /categories 导航分类 */
export const getCategories = (): Promise<NavCategory[]> =>
  http.get<unknown, NavCategory[]>('/categories')

/** GET /banners 首页轮播(后台可配; 返回空数组时前端回退按热门派生) */
export const getBanners = (): Promise<HomeBanner[]> =>
  swrGet('banners', (silent) => http.get<unknown, HomeBanner[]>('/banners', { silent }))

/** GET /categories/:pid/filters 某一级分类的筛选维度(SWR 按 pid) */
export const getFilters = (pid: number | string): Promise<Filters> =>
  swrGet(`filters:${pid}`, (silent) =>
    http.get<unknown, Filters>(`/categories/${pid}/filters`, { silent })
  )

/** GET /films 列表(keyword 全文检索 / 多维筛选 / 分页) */
export const getFilms = (
  query: FilmsQuery,
  options?: { signal?: AbortSignal }
): Promise<Paginated<Card>> =>
  http.get<unknown, Paginated<Card>>('/films', { params: query, signal: options?.signal })

/** GET /films/by-actor 演员影片列表(详情页演员名可点进入; 本库 actor 列按人名精确归集) */
export const getFilmsByActor = (
  name: string,
  page: number,
  options?: { year?: number; pid?: number; signal?: AbortSignal }
): Promise<Paginated<Card>> =>
  http.get<unknown, Paginated<Card>>('/films/by-actor', {
    // year/pid 为 0/未传 = 不筛
    params: { name, page, year: options?.year || undefined, pid: options?.pid || undefined },
    signal: options?.signal
  })

/** GET /films/by-actor/facets 演员页筛选维度计数（年份/分类） */
export interface ActorFacets {
  years: { year: number; count: number }[]
  categories: { pid: number; count: number }[]
}

export const getActorFacets = (
  name: string,
  options?: { signal?: AbortSignal }
): Promise<ActorFacets> =>
  http.get<unknown, ActorFacets>('/films/by-actor/facets', {
    params: { name },
    signal: options?.signal
  })

/** GET /hotboard 热榜(8 榜并集或单榜; 普通请求, 不用 SWR —— 筛选/分页实时反映 URL) */
export const getHotBoard = (
  query: HotBoardQuery,
  options?: { signal?: AbortSignal }
): Promise<Paginated<Card>> =>
  http.get<unknown, Paginated<Card>>('/hotboard', { params: query, signal: options?.signal })

/** GET /hotboard/filters 热榜筛选维度(榜单固定 8 榜; 年份/地区/语言/分类聚合在榜影片) */
export const getHotBoardFilters = (): Promise<HotBoardFilters> =>
  http.get<unknown, HotBoardFilters>('/hotboard/filters')

/** GET /films/classify 分类页三榜(SWR 按 pid) */
export const getClassify = (pid: number | string): Promise<ClassifyData> =>
  swrGet(`classify:${pid}`, (silent) =>
    http.get<unknown, ClassifyData>('/films/classify', { params: { pid }, silent })
  )

/** GET /films/:mid 详情 + 相关推荐(SWR 5min) */
export const getFilmDetail = (mid: number | string): Promise<FilmDetailResp> =>
  swrGet(
    `detail:${mid}`,
    (silent) => http.get<unknown, FilmDetailResp>(`/films/${mid}`, { silent }),
    300_000
  )

/** GET /films/:mid/play 播放信息 */
export const getPlayInfo = (params: {
  mid: number | string
  source?: string
  episode?: number
}): Promise<PlayInfo> =>
  http.get<unknown, PlayInfo>(`/films/${params.mid}/play`, {
    params: { source: params.source, episode: params.episode }
  })

/** GET /films/:mid/related 相关推荐 */
export const getRelated = (mid: number | string): Promise<Card[]> =>
  http.get<unknown, Card[]>(`/films/${mid}/related`)

/** GET /danmu/aggregate 按标题匹配的整集聚合弹幕（服务端按 影片名→作品→集 定位）
 *  options.signal 用于超时/卸载中止。404 = 查无作品/该集（上层标"暂无弹幕"）。 */
export const getDanmuAggregate = (
  params: {
    title: string
    episode: number
    year?: number
    from?: number
    to?: number
    epTitle?: string
    /** App 侧现算期号(A2, 2026-11-07 v2): 经他源桥接归一得来; 0 = 未提供 */
    epNum?: number
    /** P0-1b(2026-11-10): 结构化身份字段串（`v1|d=..|n=..|...`）。服务端优先采用并与 epTitle 交叉校验;
     *  未触发的集为空串（旧客户端不传 ⇒ 行为不变） */
    epk?: string
    /** 2026-11-16 方案 α：该集的**服务端 epid**（`sources[].episodes[].epid`）—— 服务端优先用它挑集，
     *  未命中会自动回退 `epk`/`epTitle`；留空（未派生）时行为与改动前一致。 */
    epid?: string
  },
  options?: { signal?: AbortSignal }
): Promise<DanmuAggregateResp> =>
  http.get<unknown, DanmuAggregateResp>('/danmu/aggregate', { params, signal: options?.signal, silent: true })

