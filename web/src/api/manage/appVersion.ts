import { http } from '../http'
import type { AxiosRequestConfig } from 'axios'

/**
 * 管理端 · APK 自升级版本维护（2026-12-15）。
 *
 * 后端契约（`/manage/app-versions`）：
 * - `GET    /manage/app-versions`        分页列表
 * - `POST   /manage/app-versions`        新建一条版本记录（body = entity.AppVersion）
 * - `DELETE /manage/app-versions/:id`    删除
 * - `POST   /manage/app-versions/apk`    multipart 上传安装包，返回 `{url}`
 *
 * 客户端（Android）只读公开面 `GET /app/version/latest?channel=`；
 * 这里维护的就是那份数据 —— `force` 即「强制更新」开关。
 */
export interface AppVersionRow {
  id: number
  /** 0 = stable（全量） / 1 = beta */
  channel: number
  versionCode: number
  versionName: string
  apkUrl: string
  changelog: string
  force: boolean
  createdAt: number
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

/** POST /manage/app-versions 新建版本记录 */
export const create = (body: {
  channel: number
  versionCode: number
  versionName: string
  apkUrl: string
  changelog: string
  force: boolean
  whitelist?: string[]
}): Promise<AppVersionRow> =>
  http.post<unknown, AppVersionRow>('/manage/app-versions', body)

/** DELETE /manage/app-versions/:id */
export const remove = (id: number, config?: AxiosRequestConfig): Promise<void> =>
  http.delete<unknown, void>(`/manage/app-versions/${id}`, config)

/** POST /manage/app-versions/apk 上传安装包（multipart），返回可直接写进 apkUrl 的地址 */
export const uploadApk = async (
  file: File,
  onProgress?: (progress: number) => void,
  signal?: AbortSignal
): Promise<string> => {
  const form = new FormData()
  // 字段名要与后端 readUpload 的约定一致（后端按第一个文件字段读取）
  form.append('file', file)
  const res = await http.post<unknown, { url: string }>('/manage/app-versions/apk', form, {
    // 上传进度由调用方行内表达，不要逐个弹 toast
    silent: true,
    signal,
    headers: { 'Content-Type': 'multipart/form-data' },
    onUploadProgress: (e) => {
      if (onProgress && e.total) onProgress(e.loaded / e.total)
    }
  })
  if (!res?.url) throw new Error('上传成功但未返回安装包地址')
  return res.url
}