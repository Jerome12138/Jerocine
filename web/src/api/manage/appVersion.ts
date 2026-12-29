import { http } from '../http'
import type { AxiosRequestConfig } from 'axios'

/**
 * 管理端 · APK 自升级版本维护（2026-12-15）。
 *
 * 后端契约（`/manage/app-versions`）：
 * - `GET    /manage/app-versions`            分页列表（含 active 状态）
 * - `POST   /manage/app-versions`            新建一条版本记录（body = entity.AppVersion）
 * - `PUT    /manage/app-versions/:id/active` 手动 生效 / 失效（设为生效要求该组当前没有生效版本，否则 409）
 * - `PATCH  /manage/app-versions/:id`        只改更新说明（已发布版本不能删除）
 * - `POST   /manage/app-versions/apk`        multipart 上传安装包，返回 `{url}`
 *
 * 客户端（Android）只读公开面 `GET /app/version/latest?channel=`；
 * 这里维护的就是那份数据 —— `force` 即「强制更新」开关。
 */
export interface AppVersionRow {
  id: number
  /** 0 = stable（全量发布） / 1 = beta（灰度白名单发布） */
  channel: number
  versionCode: number
  versionName: string
  apkUrl: string
  /** APK 文件 MD5（小写 32 位）；空/缺省 = 未知（老记录）。安卓端复用已下载缓存包前用它校验 */
  md5?: string
  changelog: string
  force: boolean
  /** 灰度白名单：用户 ID 的字符串数组。beta 必须非空（灰度白名单发布）；stable 必须为空（全量发布） */
  whitelist?: string[] | null
  createdAt: number
  /** 是否生效（2026-12-28）：每个 channel + 灰度名单 组同一时间只 1 条生效 */
  active?: boolean
}

interface PageDTO {
  current: number
  size: number
  total: number
  pageCount: number
}
interface ListResp {
  list: AppVersionRow[]
  page: PageDTO
}

export const CHANNEL_STABLE = 0
export const CHANNEL_BETA = 1

/** GET /manage/app-versions 版本列表（后端按 id DESC 排，最新在前）
 *
 *  分页参数**只认 `page`（1 起）+ `size`**（服务端 `queryInt(c, "page", 1)`）——
 *  以前这里把 `current` 原样发出去，服务端忽略 ⇒ 翻页 / 移动端「加载更多」永远回第 1 页。
 */
export const list = async (params: { page?: number; size?: number } = {}): Promise<ListResp> =>
  http.get<unknown, ListResp>('/manage/app-versions', { params })

/** POST /manage/app-versions 新建版本记录（config 可传 { silent: true }，错误提示由调用方统一接管） */
export const create = (
  body: {
    channel: number
    versionCode: number
    versionName: string
    apkUrl: string
    /** 上传接口现算的 APK MD5（小写 32 位）；手填 URL 时不传（服务端允许为空） */
    md5?: string
    changelog: string
    force: boolean
    /** channel=1（beta）必须非空；channel=0（stable）必须为空数组，否则服务端 422 */
    whitelist?: string[]
  },
  config?: AxiosRequestConfig
): Promise<AppVersionRow> => http.post<unknown, AppVersionRow>('/manage/app-versions', body, config)

/**
 * PUT /manage/app-versions/:id/active —— 手动 生效 / 失效（2026-12-28）。
 *
 * 设为生效：该 (channel + 发布范围) 组里**当前没有生效版本**才允许，否则 409（ErrVersionActiveExists）——
 * 先把当前生效的那条设为失效，再让旧版生效（2026-12-28 用户）。
 * 设为失效：只置该条。已发布的版本**不能删除**（没有 delete 接口）。
 */
export const setActive = (id: number, active: boolean, config?: AxiosRequestConfig): Promise<void> =>
  http.put<unknown, void>(`/manage/app-versions/${id}/active`, { active }, config)

/** PATCH /manage/app-versions/:id —— 只改「更新说明」 */
export const updateChangelog = (id: number, changelog: string, config?: AxiosRequestConfig): Promise<void> =>
  http.patch<unknown, void>(`/manage/app-versions/${id}`, { changelog }, config)

/** POST /manage/app-versions/apk 上传安装包（multipart），返回可直接写进 apkUrl 的地址 */
/** 上传结果：地址 + 服务端现算的 MD5（2026-12-29，安卓端复用缓存包前拿它校验） */
export interface UploadApkResult {
  url: string
  /** 小写 32 位；老服务端不返回时为空串（不阻断上传） */
  md5: string
}

export const uploadApk = async (
  file: File,
  onProgress?: (progress: number) => void,
  signal?: AbortSignal
): Promise<UploadApkResult> => {
  const form = new FormData()
  // 字段名要与后端 readUpload 的约定一致（后端按第一个文件字段读取）
  form.append('file', file)
  const res = await http.post<unknown, { url: string; md5?: string }>('/manage/app-versions/apk', form, {
    // 上传进度由调用方行内表达，不要逐个弹 toast
    silent: true,
    signal,
    headers: { 'Content-Type': 'multipart/form-data' },
    onUploadProgress: (e) => {
      if (onProgress && e.total) onProgress(e.loaded / e.total)
    }
  })
  if (!res?.url) throw new Error('上传成功但未返回安装包地址')
  return { url: res.url, md5: res.md5 ?? '' }
}