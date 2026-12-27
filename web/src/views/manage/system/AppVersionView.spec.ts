import { describe, it, expect, beforeEach, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import AppVersionView from './AppVersionView.vue'
import { useSiteStore } from '@/stores/site'
import { useViewMode } from '@/composables/useViewMode'
import ManageTable from '@/components/manage/ManageTable.vue'

const h = vi.hoisted(() => ({
  list: vi.fn(),
  create: vi.fn(),
  remove: vi.fn(),
  uploadApk: vi.fn(),
  toast: vi.fn()
}))

vi.mock('@/api', () => ({
  manageApi: {
    appVersion: {
      list: h.list,
      create: h.create,
      remove: h.remove,
      uploadApk: h.uploadApk
    },
    user: { list: vi.fn().mockResolvedValue({ list: [] }) }
  }
}))

vi.mock('@/api/http', () => ({ toast: h.toast }))

vi.mock('@/composables/useConfirm', () => ({ confirm: vi.fn().mockResolvedValue(false) }))

const APK = 'https://web.example.com/filestore/apk/Jerocine-1.2.0.apk'

function versionRow(over: Record<string, unknown> = {}) {
  return {
    id: 2,
    channel: 0,
    versionCode: 1208,
    versionName: '1.2.0',
    apkUrl: APK,
    changelog: '- 修复若干问题',
    force: false,
    whitelist: [],
    createdAt: 1766800000000,
    ...over
  }
}

async function mountView(rows: Array<Record<string, unknown>> = [versionRow()]) {
  h.list.mockResolvedValue({ list: rows, page: { current: 1, size: 20, total: rows.length, pageCount: 1 } })
  const pinia = createPinia()
  setActivePinia(pinia)
  const site = useSiteStore()
  site.basic = { domain: 'web.example.com' } as never
  const w = mount(AppVersionView, { global: { plugins: [pinia] } })
  await new Promise((r) => setTimeout(r, 10))
  return w
}

/**
 * 管理端 APK 版本页（2026-12-27）：支持链接下载 + 移动端可用。
 *
 * 锁住：页面上的下载链接是完整可点的绝对地址（与接口返回一致）；复制按钮写入剪贴板的
 * 就是这个地址；缺 apkUrl 的记录不显示下载入口而是明确提示；手机宽度下（卡片态）操作区仍有下载/复制。
 */
describe('AppVersionView 下载链接', () => {
  const writeText = vi.fn().mockResolvedValue(undefined)

  beforeEach(() => {
    vi.clearAllMocks()
    localStorage.clear()
    Object.defineProperty(navigator, 'clipboard', {
      value: { writeText },
      configurable: true
    })
  })

  it('列表里给出绝对下载链接，点链接直接下载', async () => {
    const w = await mountView()
    const link = w.find(`a[href="${APK}"]`)
    expect(link.exists()).toBe(true)
    expect(link.attributes('target')).toBe('_blank')
    expect(link.text()).toContain('Jerocine-1.2.0.apk')
  })

  it('复制链接写入的就是接口返回的完整地址', async () => {
    const w = await mountView()
    const copyBtn = w.findAll('button').find((b) => b.text().includes('复制链接'))
    expect(copyBtn).toBeTruthy()
    await copyBtn!.trigger('click')
    await new Promise((r) => setTimeout(r, 0))
    expect(writeText).toHaveBeenCalledWith(APK)
    expect(h.toast).toHaveBeenCalledWith('success', '下载链接已复制')
  })

  it('缺 apkUrl 的记录不给下载入口，明确提示缺失', async () => {
    const w = await mountView([versionRow({ id: 1, apkUrl: '' })])
    expect(w.text()).toContain('缺失（客户端不会提示）')
    expect(w.findAll('a').some((a) => a.text().includes('下载'))).toBe(false)
  })

  it('手机宽度（卡片态）下操作区仍有下载与复制链接', async () => {
    localStorage.setItem('jc-mode', 'mobile')
    const w = await mountView()
    expect(w.text()).toContain('下载')
    expect(w.findAll('button').some((b) => b.text().includes('复制链接'))).toBe(true)
    expect(w.find(`a[href="${APK}"]`).exists()).toBe(true)
  })

  it('复制失败（兜底 execCommand 也返回 false）时不能报「已复制」', async () => {
    Object.defineProperty(navigator, 'clipboard', { value: undefined, configurable: true })
    const exec = vi.fn().mockReturnValue(false)
    ;(document as unknown as { execCommand: unknown }).execCommand = exec
    const w = await mountView()
    const copyBtn = w.findAll('button').find((b) => b.text().includes('复制链接'))
    await copyBtn!.trigger('click')
    await new Promise((r) => setTimeout(r, 0))
    expect(exec).toHaveBeenCalledWith('copy')
    expect(h.toast).toHaveBeenCalledWith('error', '复制失败，请长按/右键链接手动复制')
  })

  it('非 https（无 clipboard API）时 execCommand 兜底返回 true 才提示已复制', async () => {
    Object.defineProperty(navigator, 'clipboard', { value: undefined, configurable: true })
    ;(document as unknown as { execCommand: unknown }).execCommand = vi.fn().mockReturnValue(true)
    const w = await mountView()
    const copyBtn = w.findAll('button').find((b) => b.text().includes('复制链接'))
    await copyBtn!.trigger('click')
    await new Promise((r) => setTimeout(r, 0))
    expect(h.toast).toHaveBeenCalledWith('success', '下载链接已复制')
  })
})

/**
 * 阻断项 B-1 回归（2026-12-27 评审）：分页参数必须发 page。
 *
 * 修前：list 发 `current=2` → 服务端只读 page → 永远回第 1 页 → 「加载更多」点了没反应。
 */
describe('AppVersionView 分页', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    localStorage.clear()
    Object.defineProperty(navigator, 'clipboard', { value: { writeText: vi.fn().mockResolvedValue(undefined) }, configurable: true })
  })

  it('超过一页时「加载更多」带 page=2 请求，并把第 2 页追加进来', async () => {
    const page1 = Array.from({ length: 20 }, (_, i) => versionRow({ id: 100 - i, versionName: `1.2.${20 - i}` }))
    const page2 = [versionRow({ id: 1, versionName: '0.9.9' })]
    h.list.mockImplementation((p: { page?: number; size?: number }) => {
      if (p?.size === 200) return Promise.resolve({ list: page1, page: { current: 1, size: 200, total: 21, pageCount: 1 } })
      if (p?.page === 2) return Promise.resolve({ list: page2, page: { current: 2, size: 20, total: 21, pageCount: 2 } })
      return Promise.resolve({ list: page1, page: { current: 1, size: 20, total: 21, pageCount: 2 } })
    })
    useViewMode().setMode('mobile')
    const pinia = createPinia()
    setActivePinia(pinia)
    useSiteStore().basic = { domain: 'web.example.com' } as never
    const w = mount(AppVersionView, { global: { plugins: [pinia] } })
    await new Promise((r) => setTimeout(r, 10))

    const btn = w.findAll('button').find((b) => b.text().includes('加载更多'))
    expect(btn).toBeTruthy()
    await btn!.trigger('click')
    await new Promise((r) => setTimeout(r, 10))

    const pageCalls = h.list.mock.calls.filter(([p]) => p?.size === 20)
    expect(pageCalls.length).toBeGreaterThanOrEqual(2)
    expect(pageCalls[1][0]).toEqual({ page: 2, size: 20 })
    expect(w.text()).toContain('0.9.9')
  })

  it('乱序响应：先发后到的请求不得覆盖后发的列表（请求序号守卫）', async () => {
    const oldRow = versionRow({ id: 41, versionName: '8.8.8' })
    const newRow = versionRow({ id: 42, versionName: '9.9.9' })
    const calls: Array<{ p: { page?: number; size?: number }; resolve: (v: unknown) => void }> = []
    h.list.mockImplementation(
      (p: { page?: number; size?: number }) => new Promise((resolve) => calls.push({ p, resolve }))
    )
    useViewMode().setMode('desktop')
    const pinia = createPinia()
    setActivePinia(pinia)
    useSiteStore().basic = { domain: 'web.example.com' } as never
    const w = mount(AppVersionView, { global: { plugins: [pinia] } })
    await new Promise((r) => setTimeout(r, 10))

    // 首屏 load(1) 已发出（还没回）；用户又翻到第 2 页 → load(2) 后发
    const first = calls.find((c) => c.p?.size === 20 && c.p?.page === 1)
    expect(first).toBeTruthy()
    w.findComponent(ManageTable).vm.$emit('update:current', 2)
    await new Promise((r) => setTimeout(r, 10))
    const second = calls.find((c) => c.p?.size === 20 && c.p?.page === 2)
    expect(second).toBeTruthy()

    // 后发的先回：页面呈现第 2 页
    second!.resolve({ list: [newRow], page: { current: 2, size: 20, total: 21, pageCount: 2 } })
    await new Promise((r) => setTimeout(r, 10))
    expect(w.text()).toContain('9.9.9')

    // 先发的才到（晚到）：必须被丢弃，不能把第 1 页糊到第 2 页上
    first!.resolve({ list: [oldRow], page: { current: 1, size: 20, total: 21, pageCount: 2 } })
    await new Promise((r) => setTimeout(r, 10))
    expect(w.text()).toContain('9.9.9')
    expect(w.text()).not.toContain('8.8.8')
  })
})
