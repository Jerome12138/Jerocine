/** 站点配置(GET /config/site, 对齐后端 entity.SiteConfig) */
export interface SiteConfig {
  id: number
  siteName: string
  domain: string
  logo: string
  keyword: string
  description: string
  state: number
  hint: string
  /** 站点级「后台默认主题」(000082, 2026-12-19): dark / light（只影响管理后台，前台强制暗色） */
  adminDefaultTheme?: string
  /** 直播顶栏入口开关(000038): 后端 int 直出 1=显示 / 0=隐藏(旧后端缺字段视为显示);
   *  无启用源时前端自动全隐, 该开关不生效。判断用 `!== 0`, 勿用布尔比较(0 !== false 恒真)。 */
  liveNavEnabled?: number
  /** 图床域名链(000041, 2026-11-07): 逗号分隔按序尝试 —— 第一个为主图床, 其余为备用域;
   *  封面 onerror 后在链内自动切下一个域。空/缺省 = 不启用回退(旧后端兼容)。 */
  imgFallbackHosts?: string
  /** blob 对外基址(BLOB_BASE_URL, 2026-11-09): 可为路径(/filestore/)或绝对域(https://img.xxx/)。
   *  blobImg 据此识别路径模式下的前缀; 绝对域模式下后端出参已是绝对 URL, 原样使用。 */
  fileBase?: string
  updatedAt: number
}

/** APK 版本(GET /app/version/latest) */
export interface AppVersion {
  id: number
  channel: number
  versionCode: number
  versionName: string
  apkUrl: string
  changelog: string
  force: boolean
  whitelist: string[]
  createdAt: number
}
