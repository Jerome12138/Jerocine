import type { AxiosRequestConfig } from 'axios'
import { http } from '../http'
import type { BackendPage, CollectFailure, CollectParams, CollectSource } from '@/types/manage'

const enc = encodeURIComponent

// ---- 后端契约 DTO (entity.CollectSource 子集) ----
interface SourceDTO {
  id: string
  name: string
  uri: string
  /** 站点网址(可选) */
  siteUrl?: string
  /** 标签/副标签（ncat 等外部站对源线路的标记；后台可编辑，后续供 web/安卓展示） */
  label?: string
  subLabel?: string
  resultModel: number
  grade: number
  syncPictures: boolean
  collectType: number
  intervalMs: number
  state: number // 0 启用 / 1 停用
  /** 更新时间（后端 updated_at，毫秒时间戳） */
  updatedAt: number
}

const toView = (d: SourceDTO): CollectSource => ({
  id: d.id,
  name: d.name,
  uri: d.uri,
  siteUrl: d.siteUrl || '',
  label: d.label || '',
  subLabel: d.subLabel || '',
  resultModel: d.resultModel as CollectSource['resultModel'],
  grade: d.grade as CollectSource['grade'],
  syncPictures: d.syncPictures,
  collectType: d.collectType as CollectSource['collectType'],
  state: d.state === 0,
  interval: d.intervalMs,
  updatedAt: d.updatedAt
})

const toDTO = (v: CollectSource): SourceDTO => ({
  id: v.id,
  name: v.name,
  uri: v.uri,
  siteUrl: (v.siteUrl ?? '').trim(),
  label: (v.label ?? '').trim(),
  subLabel: (v.subLabel ?? '').trim(),
  resultModel: v.resultModel,
  grade: v.grade,
  syncPictures: v.syncPictures,
  collectType: v.collectType,
  intervalMs: Number(v.interval) || 0,
  state: v.state ? 0 : 1,
  updatedAt: v.updatedAt
})

/** GET /manage/collect-sources 采集源列表 */
export const list = async (config?: AxiosRequestConfig): Promise<CollectSource[]> => {
  const data = await http.get<unknown, SourceDTO[]>('/manage/collect-sources', config)
  return (data ?? []).map(toView)
}

/** GET /manage/collect-sources/:id 采集源详情 */
export const find = async (id: string): Promise<CollectSource> =>
  toView(await http.get<unknown, SourceDTO>(`/manage/collect-sources/${enc(id)}`))

/** POST /manage/collect-sources 新增 */
export const add = (data: CollectSource): Promise<void> =>
  http.post<unknown, void>('/manage/collect-sources', toDTO(data))

/** PUT /manage/collect-sources/:id 修改 */
export const update = (data: CollectSource): Promise<void> =>
  http.put<unknown, void>(`/manage/collect-sources/${enc(data.id)}`, toDTO(data))

/** PUT /manage/collect-sources/:id 切换状态 / 同步图片(整体 upsert) */
export const change = (data: CollectSource, config?: AxiosRequestConfig): Promise<void> =>
  http.put<unknown, void>(`/manage/collect-sources/${enc(data.id)}`, toDTO(data), config)

/** DELETE /manage/collect-sources/:id 删除 */
export const remove = (id: string, config?: AxiosRequestConfig): Promise<void> =>
  http.delete<unknown, void>(`/manage/collect-sources/${enc(id)}`, config)

// ============ 实测延时 / 成功率 ============

/** 单源实测结果(后端多次探测取统计) */
export interface SourceTest {
  ok: boolean
  probes: number
  okCount: number
  latencyMs: number
  bestMs: number
  films: number
  message: string
}

/** 批量测速单条(带站点标识) */
export interface SourceTestRow extends SourceTest {
  id: string
  name: string
}

/** POST /manage/collect-sources/:id/test 单源测速(连续探测 ac=detail) */
export const test = (id: string, config?: AxiosRequestConfig): Promise<SourceTest> =>
  http.post<unknown, SourceTest>(`/manage/collect-sources/${enc(id)}/test`, undefined, config)

/** POST /manage/collect-sources/test 全部源并发测速 */
export const testAll = (config?: AxiosRequestConfig): Promise<SourceTestRow[]> =>
  http.post<unknown, SourceTestRow[]>('/manage/collect-sources/test', undefined, config)

/** 采集源健康度(持久化, 含自动停采标记) */
export interface SourceHealthRow {
  id: string
  name: string
  state: boolean // 管理员启用开关(与 suppressed 正交)
  grade: number
  isMaster: boolean // 当前主站(grade=0)
  status: 'healthy' | 'degraded' | 'down' | 'unknown'
  suppressed: boolean // 连续失败达阈值被自动停采
  latencyMs: number // 采集 API 延时(服务端)
  films: number
  pageCount: number
  collected: number // 已采集片数(该源 movie_play_source 行数, 实时)
  total: number // 目录总片数(资源最全)
  playLatencyMs: number // 服务端抽样 m3u8 延时(0=未测, 播放线路排序用)
  okCount: number
  probes: number
  consecutiveFails: number
  message: string
  checkedAt: number // ms
  /** 测速拆分: 采集(服务端 API) / 播放(浏览器端) */
  apiCheckedAt: number
  playLatencyWeb: number
  playCheckedAt: number
  /** 样本 m3u8(端侧播放测速用) */
  sampleM3u8: string
  /** 近 30 天播放侧测速样本的 P90 延时(ms) 与样本数(0 = 无样本) */
  p90Ms: number
  p90Samples: number
  /** 主要分辨率（app 测速样本里出现最多的分辨率, 如 1920x1080; 空 = 无样本/未解析） */
  dominantResolution: string
  /** 质量档位（服务端评定）: preferred 优选 / normal 普通 / poor 较差 / unknown 未评 */
  tier: string
}

/** GET /manage/collect-sources/health 健康度面板 */
export const health = (): Promise<SourceHealthRow[]> =>
  http.get<unknown, SourceHealthRow[]>('/manage/collect-sources/health')

/** GET /manage/collect-sources/:id/sample-m3u8 端侧播放测速的样本输入 */
export const sampleM3u8 = async (id: string): Promise<string> => {
  const data = await http.get<unknown, { sampleM3u8: string }>(
    `/manage/collect-sources/${enc(id)}/sample-m3u8`
  )
  return data?.sampleM3u8 ?? ''
}

/** POST /manage/collect-sources/:id/play-latency 浏览器端播放测速结果回传落库 */
export const recordPlayLatency = (id: string, ms: number, config?: AxiosRequestConfig): Promise<void> =>
  http.post<unknown, void>(`/manage/collect-sources/${enc(id)}/play-latency`, { ms }, config)

// ============ 采集任务 / 控制 ============

/** POST /manage/spider/jobs 启动采集 (duration: -1 全量 / >0 增量小时) */
export const startSpider = (data: CollectParams, config?: AxiosRequestConfig): Promise<void> =>
  http.post<unknown, void>('/manage/spider/jobs', { sourceId: data.id, duration: data.time }, config)

/** POST /manage/spider/reset 清空全部影片 + 全量重采 (confirm 须匹配服务端令牌, 不可逆) */
/** 按源清空的进度（弹窗轮询）：stage=deleting|done|failed|idle，percent 按已处理源行计。 */
export interface PurgeProgress {
  siteId: string
  stage: 'deleting' | 'done' | 'failed' | 'idle'
  total: number
  done: number
  rows: number
  percent: number
  error?: string
  startedAt?: number
  finishedAt?: number
}

/** 查询按源清空的后台派生清理进度。 */
export const sourcePurgeProgress = (id: string, config?: AxiosRequestConfig): Promise<PurgeProgress> =>
  http.get<unknown, PurgeProgress>(`/manage/spider/sources/${enc(id)}/purge-progress`, config)

/**
 * 按源清空数据（破坏性）：同步删 movie_play_source，派生表 movie_episode_epid 后台异步分批清。
 * confirm 必须等于 id（服务端校验，不一致返回 422）。
 */
export const clearSourceData = (
  id: string,
  config?: AxiosRequestConfig
): Promise<{ siteId: string; deleted: number; epidPurgeAsync: boolean; rebuildRequired: boolean }> =>
  http.delete<unknown, { siteId: string; deleted: number; epidPurgeAsync: boolean; rebuildRequired: boolean }>(
    `/manage/spider/sources/${enc(id)}/data`,
    { params: { confirm: id }, ...(config || {}) }
  )

export const resetSpider = (confirm: string, config?: AxiosRequestConfig): Promise<void> =>
  http.post<unknown, void>('/manage/spider/reset', { confirm }, config)

/** 采集任务进度 (后端 cache.JobProgress → 视图模型) */
export interface SpiderJob {
  sourceId: string
  sourceName: string
  /** 服务端仅有 running/paused/canceled/done/error 五态(cache/jobprogress.go), 无排队态 */
  state: 'running' | 'paused' | 'done' | 'error' | 'canceled'
  totalPages: number
  donePages: number
  failedPages: number
  /** 已用时长 ms; 已结束任务由 endedAt 冻结, 运行中为 now-startedAt */
  elapsedMs: number
  /** 采集时长: -1 全量 / >0 增量小时(0=未知, 重跑时按此还原) */
  hour: number
  /** 开始时间 unix 秒 */
  startedAt: number
  /** 结束时间 unix 秒(0=运行中/未知) */
  endedAt: number
  /** 失败原因(error 态) */
  error?: string
}

interface JobProgressDTO {
  sourceId: string
  name: string
  total: number
  done: number
  failed: number
  state: SpiderJob['state']
  startedAt?: number
  endedAt?: number
  hour?: number
  error?: string
}

/** GET /manage/spider/jobs 当前 + 近 30 分钟内结束的采集任务 */
export const spiderJobs = async (config?: AxiosRequestConfig): Promise<SpiderJob[]> => {
  const data = await http.get<unknown, JobProgressDTO[]>('/manage/spider/jobs', config)
  const now = Date.now()
  return (data ?? []).map((j) => {
    const startedMs = (j.startedAt ?? 0) * 1000
    // 已结束任务用 endedAt 冻结用时, 不再随轮询虚增(服务端 GC 前最长虚增 30 分钟)
    const endMs = (j.endedAt && j.endedAt > 0 ? j.endedAt * 1000 : now)
    return {
      sourceId: j.sourceId,
      sourceName: j.name,
      state: j.state,
      totalPages: j.total,
      donePages: j.done,
      failedPages: j.failed,
      hour: j.hour ?? 0,
      startedAt: j.startedAt ?? 0,
      endedAt: j.endedAt ?? 0,
      error: j.error,
      elapsedMs: startedMs ? Math.max(0, endMs - startedMs) : 0
    }
  })
}

/** POST /manage/spider/jobs/:id/pause (id 即 sourceId) */
export const spiderJobPause = (id: string, config?: AxiosRequestConfig): Promise<void> =>
  http.post<unknown, void>(`/manage/spider/jobs/${enc(id)}/pause`, undefined, config)

/** POST /manage/spider/jobs/:id/resume */
export const spiderJobResume = (id: string, config?: AxiosRequestConfig): Promise<void> =>
  http.post<unknown, void>(`/manage/spider/jobs/${enc(id)}/resume`, undefined, config)

/** POST /manage/spider/jobs/:id/cancel */
export const spiderJobCancel = (id: string, config?: AxiosRequestConfig): Promise<void> =>
  http.post<unknown, void>(`/manage/spider/jobs/${enc(id)}/cancel`, undefined, config)

// ============ 采集失败台账（页级失败补采） ============

/** 失败台账列表的响应形态（与全站分页契约一致：{list,page}） */
export interface FailurePage {
  list: CollectFailure[]
  page: BackendPage
}

/** GET /manage/collect-failures?status=&page=&size=
 *  status: -1 不限 / 0 待补采 / 1 已处理 */
export const failures = (params?: {
  status?: number
  page?: number
  size?: number
}, config?: AxiosRequestConfig): Promise<FailurePage> =>
  http.get<unknown, FailurePage>('/manage/collect-failures', { params, ...config })

/** POST /manage/collect-failures/recover {ids?}
 *  ids 为空 → 补采全部待处理；非空 → 只补这些。后台异步执行，接口立即返回 202。 */
export const recoverFailures = (
  ids?: number[],
  config?: AxiosRequestConfig
): Promise<{ accepted: boolean; pending: number }> =>
  http.post<unknown, { accepted: boolean; pending: number }>(
    '/manage/collect-failures/recover',
    { ids: ids ?? [] },
    config
  )

/** DELETE /manage/collect-failures/handled 清理已处理记录 */
export const clearHandledFailures = (config?: AxiosRequestConfig): Promise<{ deleted: number }> =>
  http.delete<unknown, { deleted: number }>('/manage/collect-failures/handled', config)
