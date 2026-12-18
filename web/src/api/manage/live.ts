import { http } from '../http'
import { invalidateCache } from '@/utils/swrCache'
import type {
  LiveSourceManage,
  LiveSourceInput,
  LiveChannelsResp,
  LiveChannelsManageResp,
  LiveChannelInput
} from '@/types/live'

/** GET /manage/live-sources 全量直播源（含停用） */
export const listLiveSources = (): Promise<{ sources: LiveSourceManage[] }> =>
  http.get<unknown, { sources: LiveSourceManage[] }>('/manage/live-sources')

/** POST /manage/live-sources 新增直播源 */
export const createLiveSource = (data: LiveSourceInput, config?: { silent?: boolean }): Promise<LiveSourceManage> =>
  http.post<unknown, LiveSourceManage>('/manage/live-sources', data, config).finally(() => {
    invalidateCache('live:')
  })

/** PUT /manage/live-sources/:id 整体覆盖直播源 */
export const updateLiveSource = (id: number, data: LiveSourceInput, config?: { silent?: boolean }): Promise<void> =>
  http.put(`/manage/live-sources/${id}`, data, config).then(() => {
    invalidateCache('live:')
  })

/**
 * POST /manage/live-sources/reorder {ids} —— 按给定顺序重写 sort。
 *
 * 重排不走 updateLiveSource：那是「整体覆盖」语义，重排时得把 name/url/kind/epgUrl
 * 一个个攒齐（漏 kind 就把咪咕源写成 m3u），而且 N 行交换要发 2N 个请求。
 */
export const reorderLiveSources = (ids: number[], config?: { silent?: boolean }): Promise<void> =>
  http.post('/manage/live-sources/reorder', { ids }, config).then(() => {
    invalidateCache('live:')
  })

/** DELETE /manage/live-sources/:id 删除直播源 */
export const deleteLiveSource = (id: number, config?: { silent?: boolean }): Promise<void> =>
  http.delete(`/manage/live-sources/${id}`, config).then(() => {
    invalidateCache('live:')
  })

/** GET /live/sources/:id/channels 频道数预览（复用公开解析端点; 停用源会 404） */
export const previewChannels = (id: number): Promise<LiveChannelsResp> =>
  http.get<unknown, LiveChannelsResp>(`/live/sources/${id}/channels`, { silent: true })

/** GET /manage/live-channels?sourceId= 频道列表（解析+覆盖层合并, 含隐藏项 + 探源标记） */
export const listLiveChannels = (sourceId: number): Promise<LiveChannelsManageResp> =>
  http.get<unknown, LiveChannelsManageResp>('/manage/live-channels', {
    params: { sourceId },
    silent: true
  })

/** PUT /manage/live-channels 频道覆盖层写入（隐藏/改名/自定义频道增改） */
export const upsertLiveChannel = (data: LiveChannelInput, config?: { silent?: boolean }): Promise<void> =>
  http.put('/manage/live-channels', data, config)

/** POST /manage/live-channels/hide-batch 批量隐藏/显示（一次请求处理多频道，避免逐条打接口） */
export const hideLiveChannelsBatch = (
  sourceId: number,
  urls: string[],
  hidden: boolean,
  config?: { silent?: boolean }
): Promise<{ affected: number }> =>
  http.post<unknown, { affected: number }>('/manage/live-channels/hide-batch', { sourceId, urls, hidden }, config)

/** POST /manage/live-sources/:id/refresh 按源重新拉取频道（清缓存重抓 m3u；内容有更新的隐藏频道自动恢复显示） */
export const refreshLiveChannels = (
  id: number,
  config?: { silent?: boolean }
): Promise<{ total: number; restored: number; fetchFailed?: boolean }> =>
  http.post<unknown, { total: number; restored: number; fetchFailed?: boolean }>(
    `/manage/live-sources/${id}/refresh`,
    {},
    config
  )

/** DELETE /manage/live-channels?sourceId=&url= 删频道（自定义物理删/解析置 hidden） */
export const deleteLiveChannel = (sourceId: number, url: string, config?: { silent?: boolean }): Promise<void> =>
  http.delete('/manage/live-channels', { params: { sourceId, url }, ...config })

/** GET /manage/live-nav 直播顶栏入口开关(000038) */
export const getLiveNav = (): Promise<{ liveNavEnabled: boolean }> =>
  http.get<unknown, { liveNavEnabled: boolean }>('/manage/live-nav')

/** PUT /manage/live-nav {liveNavEnabled} 写直播顶栏开关并失效配置缓存 */
export const updateLiveNav = (liveNavEnabled: boolean, config?: { silent?: boolean }): Promise<void> =>
  http.put<unknown, void>('/manage/live-nav', { liveNavEnabled }, config)

/** POST /manage/live-sources/:id/health/reset 恢复直播源健康（清空失败计数与停用期） */
export const resetLiveSourceHealth = (id: number, config?: { silent?: boolean }): Promise<void> =>
  http.post(`/manage/live-sources/${id}/health/reset`, {}, config).then(() => {
    invalidateCache('live:')
  })

/**
 * POST /manage/live-sources/:id/health 上报端侧探测结果（写服务端 Redis 健康缓存）。
 *
 * 探源已端侧化（服务端跨境探测不准），但结果只在浏览器内存里、刷新即丢；
 * 上报后频道列表重新加载会带回最新结果（后端 attachHealthManage 读缓存）。
 */
export const reportLiveChannelHealth = (
  id: number,
  results: ReadonlyArray<{ url: string; alive: boolean; cors: boolean }>,
  config?: { silent?: boolean }
): Promise<{ updated: number }> =>
  http.post<unknown, { updated: number }>(
    `/manage/live-sources/${id}/health`,
    { results: results.map((r) => ({ url: r.url, alive: r.alive, cors: r.cors })) },
    config
  )
