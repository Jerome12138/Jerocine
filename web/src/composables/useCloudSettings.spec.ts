import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'

/**
 * 云端设置合并的三条纪律（2026-12-04 线上反馈「广告过滤开关过一会儿自己关了」）：
 *   1. 同一会话只拉一次云端快照；
 *   2. 用户本次会话亲手改过的 key，云端不得覆盖（本地赢）；
 *   3. 登出后再登录（新会话）才重新拉取。
 */
describe('useCloudSettings：合并策略', () => {
  const cloud = vi.fn()
  let listeners: Array<(e: Event) => void> = []

  beforeEach(async () => {
    setActivePinia(createPinia())
    localStorage.clear()
    listeners = []
    vi.resetModules()
    vi.doMock('@/api/webSettings', () => ({
      getWebSettings: cloud,
      putWebSettings: vi.fn(() => Promise.resolve())
    }))
    // 记录事件监听，模拟 jc-setting-changed 派发
    const origAdd = window.addEventListener.bind(window)
    vi.spyOn(window, 'addEventListener').mockImplementation((type, fn, opts) => {
      if (type === 'jc-setting-changed') listeners.push(fn as (e: Event) => void)
      return origAdd(type, fn as EventListener, opts)
    })
  })

  afterEach(() => {
    vi.restoreAllMocks()
    cloud.mockReset()
  })

  async function boot() {
    const user = await import('@/stores/user')
    user.useUserStore().token = 'tk-1'
    const mod = await import('./useCloudSettings')
    const settings = await import('./useWebSettings')
    mod.startCloudSettingsSync()
    await Promise.resolve()
    await Promise.resolve()
    return { mod, settings }
  }

  function fireChanged(key: string) {
    for (const fn of listeners) fn(new CustomEvent('jc-setting-changed', { detail: { key } }))
  }

  it('用户打开后 token 续期不再重拉云端，开关不会被按回去', async () => {
    cloud.mockResolvedValue({ data: { 'jc-ad-filter': '0' } })
    const { settings } = await boot()
    expect(cloud).toHaveBeenCalledTimes(1)
    expect(settings.useWebSettings().adFilter.value).toBe(false) // 首次合并按云端

    // 用户手动打开
    settings.setAdFilter(true)
    fireChanged('jc-ad-filter')
    expect(settings.useWebSettings().adFilter.value).toBe(true)
    await Promise.resolve()

    // token 续期（旧实现会在这里重新 pull，把云端旧的 0 盖回来）
    const user = await import('@/stores/user')
    user.useUserStore().token = 'tk-2-renewed'
    await Promise.resolve()
    await Promise.resolve()

    expect(cloud).toHaveBeenCalledTimes(1) // 不再重拉
    expect(settings.useWebSettings().adFilter.value).toBe(true) // 开关保持打开
  })

  it('未改过的 key 仍按云端为准（跨设备同步不失效）', async () => {
    cloud.mockResolvedValue({ data: { 'jc-ad-filter': '0' } })
    const { settings } = await boot()
    expect(settings.useWebSettings().adFilter.value).toBe(false)
  })

  it('同一会话只拉一次云端快照', async () => {
    cloud.mockResolvedValue({ data: {} })
    const { mod } = await boot()
    mod.startCloudSettingsSync() // 重入保护
    await Promise.resolve()
    expect(cloud).toHaveBeenCalledTimes(1)
  })
})
