import { http } from '../http'
import type { DanmuConfigResp, DanmuConfigUpdate } from '@/types/manage'

/** GET /manage/danmu-config 读弹幕后台配置（总开关） */
export const getDanmuConfig = (): Promise<DanmuConfigResp> =>
  http.get<unknown, DanmuConfigResp>('/manage/danmu-config')

/** PUT /manage/danmu-config 保存（enabled 0/1；成功后回最新配置） */
export const saveDanmuConfig = (data: DanmuConfigUpdate, config?: { silent?: boolean }): Promise<DanmuConfigResp> =>
  http.put<unknown, DanmuConfigResp>('/manage/danmu-config', data, config)
