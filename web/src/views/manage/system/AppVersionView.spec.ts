import { describe, it, expect, beforeEach, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import AppVersionView from './AppVersionView.vue'
import { useSiteStore } from '@/stores/site'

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
})