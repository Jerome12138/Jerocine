import { describe, it, expect, beforeEach, vi } from 'vitest'

/**
 * useViewMode：三档检测（2026-12-14 重写）。
 *
 * 原文件覆盖四档（含 TV 档）+ 原生壳显示模式钩子（`__jcSetMode` / `jc-native-mode`）。
 * Web 端 TV 模式与原生壳集成都已删除，对应用例一并移除；保留三档与持久化语义。
 */
describe('useViewMode 三档检测', () => {
  beforeEach(() => {
    localStorage.removeItem('jc-mode')
    document.documentElement.removeAttribute('data-mode')
    vi.resetModules()
  })

  it('视口 600px → mobile', async () => {
    Object.defineProperty(window, 'innerWidth', { value: 600, configurable: true })
    const m = await import('@/composables/useViewMode')
    m.installViewMode()
    const v = m.useViewMode()
    expect(v.mode.value).toBe('mobile')
    expect(v.isMobile.value).toBe(true)
    expect(v.isTablet.value).toBe(false)
    expect(v.isNarrow.value).toBe(true)
  })

  it('视口 900px → tablet', async () => {
    Object.defineProperty(window, 'innerWidth', { value: 900, configurable: true })
    const m = await import('@/composables/useViewMode')
    m.installViewMode()
    const v = m.useViewMode()
    expect(v.mode.value).toBe('tablet')
    expect(v.isTablet.value).toBe(true)
    expect(v.isNarrow.value).toBe(true)
  })

  it('视口 1280px → desktop', async () => {
    Object.defineProperty(window, 'innerWidth', { value: 1280, configurable: true })
    const m = await import('@/composables/useViewMode')
    m.installViewMode()
    const v = m.useViewMode()
    expect(v.mode.value).toBe('desktop')
    expect(v.isDesktop.value).toBe(true)
    expect(v.isNarrow.value).toBe(false)
  })

  it('持久化 desktop 时忽略视口宽度', async () => {
    localStorage.setItem('jc-mode', 'desktop')
    Object.defineProperty(window, 'innerWidth', { value: 600, configurable: true })
    const m = await import('@/composables/useViewMode')
    m.installViewMode()
    const v = m.useViewMode()
    expect(v.mode.value).toBe('desktop')
    expect(document.documentElement.getAttribute('data-mode')).toBe('desktop')
  })

  /** TV 档已删除：任何视口/UA 都不再产生 'tv' */
  it('不再产生 tv 档（无 isTV 导出）', async () => {
    Object.defineProperty(window, 'innerWidth', { value: 1920, configurable: true })
    const m = await import('@/composables/useViewMode')
    m.installViewMode()
    const v = m.useViewMode()
    expect(v.mode.value).toBe('desktop')
    expect('isTV' in v).toBe(false)
  })
})