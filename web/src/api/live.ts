import { http } from './http'
import { swrGet } from '@/utils/swrCache'
import type { LiveSourcesResp, LiveChannelsResp, LiveEpgNowResp } from '@/types/live'

/** GET /live/sources 直播源列表（SWR: 源列表低频变更, 切回复用 + 后台刷新） */
export const getLiveSources = (): Promise<LiveSourcesResp> =>
  swrGet('live:sources', (silent) => http.get<unknown, LiveSourcesResp>('/live/sources', { silent }))

/** GET /live/sources/:id/channels 直播源频道列表（服务端解析 m3u + 缓存）
 *  options.signal 用于卸载中止。 */
export const getLiveChannels = (
  id: number,
  options?: { signal?: AbortSignal }
): Promise<LiveChannelsResp> =>
  http.get<unknown, LiveChannelsResp>(`/live/sources/${id}/channels`, {
    signal: options?.signal,
    silent: true
  })

/**
 * GET /live/sources/:id/epg/now 整源频道的「正在播/接下来」。
 *
 * 批量而非逐频道：频道列表动辄几十上百条，逐频道请求会把前端和服务端都打满。
 * 未配 EPG 的源返回空数组（前端据此完全不渲染）。
 */
export const getLiveEpgNow = (
  id: number,
  options?: { signal?: AbortSignal; silent?: boolean }
): Promise<LiveEpgNowResp> =>
  http.get<unknown, LiveEpgNowResp>(`/live/sources/${id}/epg/now`, {
    signal: options?.signal,
    silent: options?.silent ?? true
  })
