import { ref } from 'vue'

/**
 * 主题（2026-12-18 统一；2026-12-19 起亮色只对管理后台开放）
 * - 只有 亮 / 暗 两套（不做高对比主题）；默认 dark。
 * - 状态落在 <html data-theme="dark|light">，主题令牌在 assets/styles/theme.css 里成对定义。
 * - **亮色只在管理后台（route.meta.layout === 'manage'）生效**：前台 / 认证 / 错误页一律强制暗色；
 *   用户偏好仍存 localStorage['jc-theme']（只记录管理后台的选择），回前台不改写它，回后台自动恢复。
 * - 首屏预涂在 index.html 的内联脚本（/manage 路径 + 存量 light 才涂 light，避免错色帧）。
 */
export type ThemeName = 'dark' | 'light'

/** 亮色主题开关（只作用于管理后台；用户 2026-12-18：亮色主题只给后台开发） */
export const LIGHT_THEME_ENABLED = true

export const THEME_STORAGE_KEY = 'jc-theme'
const THEME_COLOR: Record<ThemeName, string> = { dark: '#0b0b0f', light: '#f5f6f8' }

/** 存储偏好（= 管理后台用户自选）；仅在 manage 生效 */
const preferred = ref<ThemeName>('dark')
/** 是否有本地存储偏好（没存过 → 用站点级默认主题 defaultPref） */
let hasStored = false
/** 站点级「后台默认主题」(site_config.admin_default_theme, 000082)：未自选主题的后台用户默认值 */
let defaultPref: ThemeName = 'dark'
/** 当前实际生效的主题 */
const theme = ref<ThemeName>('dark')
/** 当前所在 surface：manage = 管理后台（可亮色）/ public = 其余（强制暗色） */
let surface: 'manage' | 'public' = 'public'

/** 把存量偏好值 + 开关状态映成实际生效的主题（纯函数，供单测） */
export function resolveTheme(
  saved: string | null | undefined,
  lightEnabled: boolean = LIGHT_THEME_ENABLED
): ThemeName {
  return saved === 'light' && lightEnabled ? 'light' : 'dark'
}

function normalize(v: string | null | undefined): ThemeName {
  return v === 'light' ? 'light' : 'dark'
}

function apply(t: ThemeName): void {
  if (typeof document === 'undefined') return
  const root = document.documentElement
  root.setAttribute('data-theme', t)
  root.style.colorScheme = t
  const meta = document.querySelector('meta[name="theme-color"]')
  if (meta) meta.setAttribute('content', THEME_COLOR[t])
}

/** 未自选过时用站点级默认主题 */
function effectivePreference(): ThemeName {
  return hasStored ? preferred.value : defaultPref
}

/** 按「偏好 × 开关 × 所在 surface」算出生效主题并落到 DOM */
function refresh(): void {
  const t: ThemeName =
    effectivePreference() === 'light' && LIGHT_THEME_ENABLED && surface === 'manage' ? 'light' : 'dark'
  theme.value = t
  apply(t)
}

/**
 * 站点级「后台默认主题」配置（管理端 系统设置 → 站点信息 保存；SiteConfig.adminDefaultTheme）。
 * 只影响**未自选主题**的后台用户；用户手动切过主题（localStorage 有值）后以用户自己的为准。
 */
export function setDefaultThemePreference(t: string | undefined): void {
  const next: ThemeName = t === 'light' && LIGHT_THEME_ENABLED ? 'light' : 'dark'
  if (next === defaultPref) return
  defaultPref = next
  refresh()
}

/** 启动时调用一次：读偏好（与 index.html 预涂一致） */
export function initTheme(): void {
  try {
    const saved = localStorage.getItem(THEME_STORAGE_KEY)
    hasStored = saved !== null
    preferred.value = normalize(saved)
  } catch {
    hasStored = false
    preferred.value = 'dark'
  }
  refresh()
}

export function setTheme(t: ThemeName): void {
  if (t === 'light' && !LIGHT_THEME_ENABLED) return
  hasStored = true
  preferred.value = normalize(t)
  try {
    localStorage.setItem(THEME_STORAGE_KEY, preferred.value)
  } catch {
    /* ignore */
  }
  refresh()
}

export function toggleTheme(): void {
  if (!LIGHT_THEME_ENABLED) return
  setTheme(theme.value === 'dark' ? 'light' : 'dark')
}

/**
 * 路由布局变化时由 App.vue 调用：亮色只在管理后台生效。
 * 前台/认证/错误页（public）强制暗色，但不改写存储偏好（回后台仍是用户的亮色）。
 */
export function syncThemeSurface(layout: string | undefined): void {
  surface = layout === 'manage' ? 'manage' : 'public'
  refresh()
}

export function useTheme() {
  return { theme, setTheme, toggleTheme }
}