import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'

/**
 * useTheme（2026-12-18 统一；2026-12-19 起亮色只对管理后台开放）
 *
 * 断言：
 *  1. 开关已开（LIGHT_THEME_ENABLED=true），但亮色只在 surface='manage' 生效；
 *  2. 前台（surface='public'）即使存量偏好 light 也强制暗色，且不改写存储偏好；
 *  3. 进管理后台（syncThemeSurface('manage')）→ 存量 light 自动生效；
 *  4. 管理后台 toggle/setTheme 写存储；回前台再回后台恢复；
 *  5. 纯函数 resolveTheme 的取值规则。
 */
describe('useTheme（亮色只给管理后台）', () => {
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

  it('亮色开关已开（LIGHT_THEME_ENABLED=true）', async () => {
    const m = await import('@/composables/useTheme')
    expect(m.LIGHT_THEME_ENABLED).toBe(true)
  })

  it('前台 surface：initTheme 后即便存量 light 也恒暗色（不改写存储偏好）', async () => {
    localStorage.setItem('jc-theme', 'light')
    const m = await import('@/composables/useTheme')
    m.initTheme()
    m.syncThemeSurface('public')
    expect(m.useTheme().theme.value).toBe('dark')
    expect(document.documentElement.getAttribute('data-theme')).toBe('dark')
    expect(localStorage.getItem('jc-theme')).toBe('light')
  })

  it('进管理后台：存量 light 自动生效；回前台强制暗色但偏好保留（再回后台又亮）', async () => {
    localStorage.setItem('jc-theme', 'light')
    const m = await import('@/composables/useTheme')
    m.initTheme()
    m.syncThemeSurface('manage')
    expect(m.useTheme().theme.value).toBe('light')
    expect(document.documentElement.getAttribute('data-theme')).toBe('light')
    m.syncThemeSurface('public')
    expect(m.useTheme().theme.value).toBe('dark')
    expect(localStorage.getItem('jc-theme')).toBe('light')
    m.syncThemeSurface('manage')
    expect(m.useTheme().theme.value).toBe('light')
  })

  it('管理后台 toggleTheme：暗→亮（写存储）→暗；setTheme 也写存储', async () => {
    const m = await import('@/composables/useTheme')
    m.initTheme()
    m.syncThemeSurface('manage')
    expect(m.useTheme().theme.value).toBe('dark')
    m.toggleTheme()
    expect(m.useTheme().theme.value).toBe('light')
    expect(localStorage.getItem('jc-theme')).toBe('light')
    m.toggleTheme()
    expect(m.useTheme().theme.value).toBe('dark')
    expect(localStorage.getItem('jc-theme')).toBe('dark')
    m.setTheme('light')
    expect(localStorage.getItem('jc-theme')).toBe('light')
  })

  it('前台调 toggleTheme：不改生效主题（仍暗），偏好会被记下但前台不生效', async () => {
    const m = await import('@/composables/useTheme')
    m.initTheme()
    m.syncThemeSurface('public')
    m.toggleTheme()
    expect(m.useTheme().theme.value).toBe('dark')
    expect(document.documentElement.getAttribute('data-theme')).toBe('dark')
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
describe('useTheme 站点级默认主题（adminDefaultTheme）', () => {
  beforeEach(() => {
    localStorage.removeItem('jc-theme')
    document.documentElement.removeAttribute('data-theme')
    vi.resetModules()
  })
  afterEach(() => localStorage.removeItem('jc-theme'))

  it('未自选主题（无 localStorage）→ 后台跟随站点默认（light 生效）', async () => {
    const m = await import('@/composables/useTheme')
    m.initTheme()
    m.syncThemeSurface('manage')
    expect(m.useTheme().theme.value).toBe('dark')
    m.setDefaultThemePreference('light')
    expect(m.useTheme().theme.value).toBe('light')
    // 非 light 值一律回退 dark
    m.setDefaultThemePreference('weird')
    expect(m.useTheme().theme.value).toBe('dark')
  })

  it('用户自选过主题（localStorage 有值）→ 以用户自己的为准，不被站点默认覆盖', async () => {
    localStorage.setItem('jc-theme', 'dark')
    const m = await import('@/composables/useTheme')
    m.initTheme()
    m.syncThemeSurface('manage')
    m.setDefaultThemePreference('light')
    expect(m.useTheme().theme.value).toBe('dark')
  })
})
