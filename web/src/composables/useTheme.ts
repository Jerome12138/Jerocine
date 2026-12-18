import { ref } from 'vue'

/**
 * 主题（2026-12-18 统一）
 * - 只有 亮 / 暗 两套（不做高对比主题）；默认 dark。
 * - 状态落在 <html data-theme="dark|light">，主题令牌在 assets/styles/theme.css 里成对定义。
 * - 首屏预涂在 index.html 的内联脚本（避免亮色用户看到一帧暗色）；这里负责运行时切换。
 * - 偏好存 localStorage['jc-theme']；不云同步。
 */
export type ThemeName = 'dark' | 'light'

/**
 * 亮色主题开关（2026-12-18 起暂时禁用 —— 亮色还没调好）。
 * 令牌与组件都保留在树里；调好之后把这里改成 true，并同步 index.html 的首屏预涂注释即可恢复。
 */
export const LIGHT_THEME_ENABLED = false

export const THEME_STORAGE_KEY = 'jc-theme'
const THEME_COLOR: Record<ThemeName, string> = { dark: '#0b0b0f', light: '#f5f6f8' }

const theme = ref<ThemeName>('dark')

/** 把存量偏好值 + 开关状态映成实际生效的主题（纯函数，供单测） */
export function resolveTheme(
  saved: string | null | undefined,
  lightEnabled: boolean = LIGHT_THEME_ENABLED
): ThemeName {
  return saved === 'light' && lightEnabled ? 'light' : 'dark'
}

function normalize(v: string | null | undefined): ThemeName {
  return resolveTheme(v)
}

function apply(t: ThemeName): void {
  if (typeof document === 'undefined') return
  const root = document.documentElement
  root.setAttribute('data-theme', t)
  root.style.colorScheme = t
  const meta = document.querySelector('meta[name="theme-color"]')
  if (meta) meta.setAttribute('content', THEME_COLOR[t])
}

/** 启动时调用一次：与 index.html 预涂保持一致，并把 ref 同步到真实值 */
export function initTheme(): void {
  let saved: string | null = null
  try {
    saved = localStorage.getItem(THEME_STORAGE_KEY)
  } catch {
    /* 隐私模式 / 禁用存储 → 用默认暗色 */
  }
  const t = normalize(saved)
  theme.value = t
  apply(t)
}

export function setTheme(t: ThemeName): void {
  // 亮色禁用期：切亮色的请求直接忽略（存量 localStorage 里的 light 也不生效）
  if (t === 'light' && !LIGHT_THEME_ENABLED) return
  const next = normalize(t)
  theme.value = next
  apply(next)
  try {
    localStorage.setItem(THEME_STORAGE_KEY, next)
  } catch {
    /* ignore */
  }
}

export function toggleTheme(): void {
  if (!LIGHT_THEME_ENABLED) return
  setTheme(theme.value === 'dark' ? 'light' : 'dark')
}

export function useTheme() {
  return { theme, setTheme, toggleTheme }
}
