import { ref } from 'vue'

/**
 * 主题（2026-12-18 统一）
 * - 只有 亮 / 暗 两套（不做高对比主题）；默认 dark。
 * - 状态落在 <html data-theme="dark|light">，主题令牌在 assets/styles/theme.css 里成对定义。
 * - 首屏预涂在 index.html 的内联脚本（避免亮色用户看到一帧暗色）；这里负责运行时切换。
 * - 偏好存 localStorage['jc-theme']；不云同步。
 */
export type ThemeName = 'dark' | 'light'

export const THEME_STORAGE_KEY = 'jc-theme'
const THEME_COLOR: Record<ThemeName, string> = { dark: '#0b0b0f', light: '#f5f6f8' }

const theme = ref<ThemeName>('dark')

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
  setTheme(theme.value === 'dark' ? 'light' : 'dark')
}

export function useTheme() {
  return { theme, setTheme, toggleTheme }
}
