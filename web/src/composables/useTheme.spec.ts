import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'

/**
 * useTheme（2026-12-18 统一；亮色主题当前禁用 —— LIGHT_THEME_ENABLED=false）
 *
 * 断言：
 *  1. 亮色禁用期间：启动/切换都只落到 dark，存量 localStorage['jc-theme']=light 不生效，也不被改写；
 *  2. 恢复亮色时的取值规则 `resolveTheme(saved, lightEnabled)` 没坏。
 */
describe('useTheme', () => {
  const ORIGINAL = document.documentElement.getAttribute('data-theme')

  beforeEach(() => {
    localStorage.removeItem('jc-theme')
    document.documentElement.removeAttribute('data-theme')
    vi.resetModules()
  })

  afterEach(() => {
    if (ORIGINAL === null) document.documentElement.removeAttribute('data-theme')
    else document.documentElement.setAttribute('data-theme', ORIGINAL)
    localStorage.removeItem('jc-theme')
  })

  it('亮色当前被禁用（LIGHT_THEME_ENABLED=false）', async () => {
    const m = await import('@/composables/useTheme')
    expect(m.LIGHT_THEME_ENABLED).toBe(false)
  })

  it('禁用期：initTheme 恒暗色，即使 localStorage 存着 light', async () => {
    localStorage.setItem('jc-theme', 'light')
    const m = await import('@/composables/useTheme')
    m.initTheme()
    expect(m.useTheme().theme.value).toBe('dark')
    expect(document.documentElement.getAttribute('data-theme')).toBe('dark')
    // 存量偏好保留，恢复亮色后可自动生效
    expect(localStorage.getItem('jc-theme')).toBe('light')
  })

  it('禁用期：toggleTheme / setTheme(light) 都不生效、也不写存储', async () => {
    const m = await import('@/composables/useTheme')
    m.initTheme()
    m.toggleTheme()
    expect(m.useTheme().theme.value).toBe('dark')
    m.setTheme('light')
    expect(m.useTheme().theme.value).toBe('dark')
    expect(document.documentElement.getAttribute('data-theme')).toBe('dark')
    expect(localStorage.getItem('jc-theme')).toBeNull()
  })

  it('取值规则：resolveTheme —— 开关关时 light 一律归 dark；开着时尊重存量偏好', async () => {
    const m = await import('@/composables/useTheme')
    expect(m.resolveTheme('light', false)).toBe('dark')
    expect(m.resolveTheme('dark', false)).toBe('dark')
    expect(m.resolveTheme(null, false)).toBe('dark')
    expect(m.resolveTheme('light', true)).toBe('light')
    expect(m.resolveTheme('dark', true)).toBe('dark')
    expect(m.resolveTheme(null, true)).toBe('dark')
    expect(m.resolveTheme('weird', true)).toBe('dark')
  })
})