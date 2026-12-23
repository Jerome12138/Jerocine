import { http } from '../http'
import type { AxiosRequestConfig } from 'axios'
import type { Banner, BannerBoard, HotRefreshReport } from '@/types/manage'

const enc = encodeURIComponent

/** POST /manage/hot/refresh 立即刷新豆瓣榜单(ApplyHot + 热榜快照 + 轮播候选派生), 返回本轮观测值。
 *  实测 1-2 分钟(服务端 10min 硬上限), 必须覆盖 http 实例默认 80s timeout, 否则 axios 超时
 *  中止后前端报"刷新失败", 而服务端 WithoutCancel 照常跑完落库(manage.go runHotRefresh)。 */
export const refreshHotBoard = (): Promise<HotRefreshReport> =>
  http.post<unknown, HotRefreshReport>('/manage/hot/refresh', undefined, { timeout: 600_000, silent: true })

/** GET /manage/banners/effective 管理视图：生效位(前5, 手动+自动补位) + 未生效配置行 */
export const board = (): Promise<BannerBoard> =>
  http.get<unknown, BannerBoard>('/manage/banners/effective')

/** POST /manage/banners/move 生效位排序（手动位换位 / 自动位上移转手动），返回新 Board;
 *  config 透传(调用方 silent:true 时提示由 useAsyncAction 单点负责) */
export const move = (slot: number, dir: 'up' | 'down', config?: AxiosRequestConfig): Promise<BannerBoard> =>
  http.post<unknown, BannerBoard>('/manage/banners/move', { slot, dir }, config)

/** POST /manage/banners 新建（slot = 钉入位置，采纳自动位时传）；PUT /manage/banners/:id 更新;
 *  config 透传(调用方 silent:true 时提示由 useAsyncAction 单点负责) */
export const save = (data: Partial<Banner> & { id: number }, slot?: number, config?: AxiosRequestConfig): Promise<Banner> =>
  data.id > 0
    ? http.put<unknown, Banner>(`/manage/banners/${enc(data.id)}`, data, config)
    : http.post<unknown, Banner>('/manage/banners', slot === undefined ? data : { ...data, slot }, config)

/** DELETE /manage/banners/:id */
export const remove = (id: number, config?: AxiosRequestConfig): Promise<void> =>
  http.delete<unknown, void>(`/manage/banners/${enc(id)}`, config)

/** POST /manage/banners/disable 幂等屏蔽影片自动补位(候选位「禁用」, 永不重复新增行) */
export const disableByMid = (mid: number, config?: AxiosRequestConfig): Promise<BannerBoard> =>
  http.post<unknown, BannerBoard>('/manage/banners/disable', { mid }, config)

/** POST /manage/backdrop/fill 手动触发单片 TMDB 横图回填。返回 status: already/miss/filled。
 *  silent: 结果按 status 定制文案(silent 关闭拦截器通用「操作成功」), 由调用方自管提示。
 *  keyword/year 可选：弹窗允许改搜索词重试（给了 keyword 时后端忽略「已有 / 已判 miss」直接重查） */
export const fillBackdrop = (
  mid: number,
  keyword = '',
  year = 0
): Promise<{ mid: number; status: 'already' | 'miss' | 'filled' }> =>
  http.post<unknown, { mid: number; status: 'already' | 'miss' | 'filled' }>(
    '/manage/backdrop/fill',
    { mid, keyword, year },
    { silent: true }
  )

/** 豆瓣影评搜索链接(按片名) */
export const doubanSearchUrl = (name: string): string =>
  `https://search.douban.com/movie/subject_search?search_text=${encodeURIComponent(name)}`
