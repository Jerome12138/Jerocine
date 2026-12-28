import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import AppVersionView from './AppVersionView.vue'
import ManageTable from '@/components/manage/ManageTable.vue'
import ManageDialogHost from '@/components/manage/ManageDialogHost.vue'
import { answerManageDialog, manageDialogHostMounted, manageDialogState } from '@/composables/useManageDialog'
import { answerConfirm, confirmState } from '@/composables/useConfirm'
import { useSiteStore } from '@/stores/site'
import { useViewMode } from '@/composables/useViewMode'

const h = vi.hoisted(() => ({
  list: vi.fn(),
  create: vi.fn(),
  setActive: vi.fn(),
  updateChangelog: vi.fn(),
  uploadApk: vi.fn(),
  userList: vi.fn(),
  toast: vi.fn()
}))

vi.mock('@/api', () => ({
  manageApi: {
    appVersion: {
      list: h.list,
      create: h.create,
      setActive: h.setActive,
      updateChangelog: h.updateChangelog,
      uploadApk: h.uploadApk
    },
    user: { list: h.userList }
  }
}))

vi.mock('@/api/http', () => ({ toast: h.toast }))

const APK = 'https://web.example.com/filestore/apk/Jerocine-1.2.0.apk'

const USERS = [
  { ID: 10000, userName: 'jerome' },
  { ID: 10001, userName: 'claudebot' },
  { ID: 10002, userName: 'yajing' }
]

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
    active: true,
    createdAt: 1766800000000,
    ...over
  }
}

function mockLists(rows: Array<Record<string, unknown>>) {
  h.list.mockResolvedValue({ list: rows, page: { current: 1, size: 20, total: rows.length, pageCount: 1 } })
  h.userList.mockResolvedValue({ list: USERS, page: { current: 1, size: 200, total: USERS.length } })
}

let w: VueWrapper | null = null
let wh: VueWrapper | null = null

async function mountView(rows: Array<Record<string, unknown>> = [versionRow()]) {
  mockLists(rows)
  const pinia = createPinia()
  setActivePinia(pinia)
  const site = useSiteStore()
  site.basic = { domain: 'web.example.com' } as never
  const page = mount(AppVersionView, { global: { plugins: [pinia] } })
  await new Promise((r) => setTimeout(r, 10))
  w = page
  return page
}

async function mountViewWithDialogHost(rows: Array<Record<string, unknown>> = [versionRow()]) {
  const page = await mountView(rows)
  wh = mount(ManageDialogHost, { attachTo: document.body })
  await flushPromises()
  return page
}

/** 弹窗里把渠道切到 beta（灰度）—— 灰度白名单选择器只在 beta 渠道出现（2026-12-28） */
async function switchDialogChannelToBeta(): Promise<void> {
  const trigger = Array.from(
    document.body.querySelectorAll<HTMLButtonElement>('button[role="combobox"]')
  ).find((b) => (b.textContent ?? '').includes('stable'))
  expect(trigger, '应有渠道选择器').toBeTruthy()
  trigger!.click()
  await flushPromises()
  const opt = Array.from(
    document.body.querySelectorAll<HTMLButtonElement>('button[role="option"]')
  ).find((b) => (b.textContent ?? '').includes('beta'))
  expect(opt, '应能选到 beta 渠道').toBeTruthy()
  opt!.click()
  await flushPromises()
}

beforeEach(() => {
  vi.clearAllMocks()
  localStorage.clear()
  useViewMode().setMode('desktop')
  Object.defineProperty(navigator, 'clipboard', {
    value: { writeText: vi.fn().mockResolvedValue(undefined) },
    configurable: true
  })
  document.body.innerHTML = ''
  manageDialogHostMounted.value = false
  if (manageDialogState.resolve) {
    answerManageDialog({ type: 'close' })
  }
  manageDialogState.visible = false
  // 确认框是模块级单例：每个用例前清干净，否则上一条未回答的 confirm 会串进来
  confirmState.visible = false
  confirmState.resolve = null
})

afterEach(async () => {
  wh?.unmount()
  w?.unmount()
  wh = null
  w = null
  await flushPromises()
})

/**
 * 管理端 APK 版本页（2026-12-27 起；2026-12-28 改版）。
 *
 * 2026-12-28 用户要求：去 ID 列、发布范围列显示用户名、安装包列只放下载链接（不放复制链接）、
 * 已发布版本不能删除而改为 状态（生效/失效 controllable）、可编辑更新说明、整页占满高度。
 */
describe('AppVersionView 下载链接与列', () => {
  it('列表里给出绝对下载链接，带 download 属性（点链接直接下载）', async () => {
    const w = await mountView()
    const link = w.find(`a[href="${APK}"]`)
    expect(link.exists()).toBe(true)
    expect(link.attributes('target')).toBe('_blank')
    expect(link.attributes('download')).toBe('Jerocine-1.2.0.apk')
    expect(link.text()).toContain('Jerocine-1.2.0.apk')
  })

  it('安装包列不再放「复制链接」按钮（2026-12-28 用户要求）', async () => {
    const w = await mountView()
    expect(w.findAll('button').some((b) => b.text().includes('复制链接'))).toBe(false)
  })

  it('缺 apkUrl 的记录不给下载入口，明确提示缺失', async () => {
    const w = await mountView([versionRow({ id: 1, apkUrl: '' })])
    expect(w.text()).toContain('缺失（客户端不会提示）')
    expect(w.findAll('a').some((a) => a.text().includes('下载'))).toBe(false)
  })

  it('手机宽度（卡片态）下安装包列的下载链接仍在', async () => {
    localStorage.setItem('jc-mode', 'mobile')
    const w = await mountView()
    expect(w.find(`a[href="${APK}"]`).exists()).toBe(true)
  })

  it('表格去掉 ID 列', async () => {
    const w = await mountView()
    const headers = w.findAll('th').map((th) => th.text())
    expect(headers).not.toContain('ID')
    expect(w.text()).not.toContain('#2')
  })

  it('发布范围列显示用户名而不是 ID；空名单显示「全量」', async () => {
    const w = await mountView([
      versionRow({ id: 5, whitelist: ['10001', '10002'] }),
      versionRow({ id: 4, whitelist: [] })
    ])
    expect(w.text()).toContain('claudebot')
    expect(w.text()).toContain('yajing')
    expect(w.text()).not.toContain('10001')
    expect(w.text()).toContain('全量')
  })

  it('发布范围列里的已删用户退回 #id，不静默消失', async () => {
    const w = await mountView([versionRow({ id: 5, whitelist: ['99999'] })])
    expect(w.text()).toContain('#99999')
  })

  it('状态列显示 生效中 / 已失效；已发布版本没有「删除」入口', async () => {
    const w = await mountView([
      versionRow({ id: 5, active: true }),
      versionRow({ id: 4, active: false })
    ])
    expect(w.text()).toContain('生效中')
    expect(w.text()).toContain('已失效')
    expect(w.find('[aria-label="删除这条版本记录"]').exists()).toBe(false)
    expect(w.findAll('button').some((b) => b.text().trim() === '删除')).toBe(false)
  })

  it('点「设为失效」→ 先弹确认框（写清影响）→ 确认后才调 setActive(id, false) 并重拉列表', async () => {
    const w = await mountView([versionRow({ id: 5, active: true })])
    const btn = w.findAll('button').find((b) => b.text() === '设为失效')
    expect(btn).toBeTruthy()
    await btn!.trigger('click')
    await flushPromises()
    // 2026-12-28 晚间用户：按钮触发前必须弹窗确认并写清影响
    expect(confirmState.visible).toBe(true)
    expect(confirmState.title).toBe('设为失效？')
    expect(confirmState.desc).toContain('1.2.0')
    expect(confirmState.danger).toBe(true)
    // 2026-12-28 用户：别拼那么多「全量」—— 一条足够；长文案分行写（\n）
    expect(confirmState.desc.match(/全量/g) ?? []).toHaveLength(1)
    expect(confirmState.desc).toContain('\n')
    expect(h.setActive).not.toHaveBeenCalled()
    // 取消 → 什么都不发生
    answerConfirm(false)
    await flushPromises()
    expect(h.setActive).not.toHaveBeenCalled()

    // 再点一次并确认 → 才真的调接口
    await btn!.trigger('click')
    await flushPromises()
    answerConfirm(true)
    await flushPromises()
    expect(h.setActive).toHaveBeenCalledWith(5, false, { silent: true })
    expect(h.toast).toHaveBeenCalledWith('success', '已设为失效')
  })

  it('点「设为生效」→ 弹确认框 → 确认后调 setActive(id, true)', async () => {
    const w = await mountView([versionRow({ id: 6, active: false })])
    const btn = w.findAll('button').find((b) => b.text() === '设为生效')
    expect(btn).toBeTruthy()
    await btn!.trigger('click')
    await flushPromises()
    expect(confirmState.visible).toBe(true)
    expect(confirmState.title).toBe('设为生效？')
    expect(confirmState.danger).toBe(false)
    expect(confirmState.desc).toContain('全量版本生效后')
    expect(confirmState.desc.match(/全量/g) ?? []).toHaveLength(2) // 「stable（全量）」+ 「全量版本生效后」各一次，不再叠「全量（所有客户端）」
    expect(confirmState.desc).toContain('\n')
    answerConfirm(true)
    await flushPromises()
    expect(h.setActive).toHaveBeenCalledWith(6, true, { silent: true })
    expect(h.toast).toHaveBeenCalledWith('success', '已设为生效')
  })

  it('两个按钮用颜色区分：失效=danger（红）、生效=success（绿）', async () => {
    const w = await mountView([
      versionRow({ id: 7, active: true }),
      versionRow({ id: 8, active: false, channel: 1, whitelist: ['10001'] })
    ])
    const offBtn = w.findAll('button').find((b) => b.text() === '设为失效')
    const onBtn = w.findAll('button').find((b) => b.text() === '设为生效')
    expect(offBtn!.attributes('data-type')).toBe('danger')
    expect(onBtn!.attributes('data-type')).toBe('success')
  })

  it('同组已有生效版本时，旧版的「设为生效」置灰（必须先把它设为失效）', async () => {
    const w = await mountView([
      versionRow({ id: 9, active: true, channel: 0 }),
      versionRow({ id: 10, active: false, channel: 0 })
    ])
    const btn = w.findAll('button').find((b) => b.text() === '设为生效')
    expect(btn).toBeTruthy()
    expect(btn!.attributes('disabled')).toBeDefined()
    expect(btn!.attributes('title')).toContain('请先把它设为失效')

    // 别的发布范围（beta + 名单）的生效版本不挡 stable 全量
    const w2 = await mountView([
      versionRow({ id: 11, active: true, channel: 1, whitelist: ['10001'] }),
      versionRow({ id: 12, active: false, channel: 0 })
    ])
    const btn2 = w2.findAll('button').find((b) => b.text() === '设为生效')
    expect(btn2!.attributes('disabled')).toBeUndefined()
  })

  it('服务端 409（已有生效版本）→ 把可读错误 toast 出来', async () => {
    const w = await mountView([versionRow({ id: 13, active: false })])
    h.setActive.mockRejectedValueOnce(new Error('该发布范围已有生效版本，请先把它设为失效，再让这条生效'))
    await w.findAll('button').find((b) => b.text() === '设为生效')!.trigger('click')
    await flushPromises()
    answerConfirm(true)
    await flushPromises()
    expect(h.toast).toHaveBeenCalledWith('error', '该发布范围已有生效版本，请先把它设为失效，再让这条生效')
  })

  it('点「新增版本」→ 打开弹窗（openManageDialog 的 component = 新增版本表单）', async () => {
    const w = await mountViewWithDialogHost()
    const btn = w.findAll('button').find((b) => b.text().includes('新增版本'))
    expect(btn, '应有「新增版本」按钮').toBeTruthy()
    await btn!.trigger('click')
    await flushPromises()
    expect(manageDialogState.visible).toBe(true)
    expect(manageDialogState.title).toBe('新增版本')
    expect(manageDialogState.component).toBeTruthy()
    // 默认渠道 = stable（全量）：不显示灰度白名单选择器（说明在渠道字段下）
    expect(document.body.textContent).toContain('stable 全量发布；beta 灰度白名单发布')
    // 切到 beta（灰度）才出现「灰度白名单」选择器（2026-12-28 用户）
    await switchDialogChannelToBeta()
    expect(document.body.textContent).toContain('灰度白名单')
  })

  it('用户列表上次没拉到 → 点「新增版本」先补拉用户列表，弹窗里选择器能选到用户名', async () => {
    h.list.mockResolvedValue({ list: [versionRow()], page: { current: 1, size: 20, total: 1, pageCount: 1 } })
    h.userList.mockRejectedValueOnce(new Error('boom'))
    h.userList.mockResolvedValue({ list: USERS, page: { current: 1, size: 200, total: USERS.length } })
    const pinia = createPinia()
    setActivePinia(pinia)
    useSiteStore().basic = { domain: 'web.example.com' } as never
    const page = mount(AppVersionView, { global: { plugins: [pinia] } })
    w = page
    await new Promise((r) => setTimeout(r, 10)) // 首屏 loadUsers 失败 → users=[]
    wh = mount(ManageDialogHost, { attachTo: document.body })
    await flushPromises()

    await page.findAll('button').find((b) => b.text().includes('新增版本'))!.trigger('click')
    await flushPromises()
    expect(manageDialogState.visible).toBe(true)
    // 打开弹窗时补拉到了用户列表（第 2 次调用）→ 选择器展开能看到用户名
    expect(h.userList.mock.calls.length).toBeGreaterThanOrEqual(2)
    // 选择器只在 beta（灰度）渠道出现
    await switchDialogChannelToBeta()
    const trigger = document.body.querySelector('.jc-user-picker button[role="combobox"]') as HTMLButtonElement | null
    expect(trigger).toBeTruthy()
    trigger!.click()
    await flushPromises()
    expect(document.body.textContent).toContain('claudebot')
  })

  it('点「编辑说明」→ 打开更新说明弹窗（已发布版本只能改说明）', async () => {
    const w = await mountViewWithDialogHost([versionRow({ id: 5 })])
    const btn = w.findAll('button').find((b) => b.text().includes('编辑说明'))
    expect(btn).toBeTruthy()
    await btn!.trigger('click')
    await flushPromises()
    expect(manageDialogState.visible).toBe(true)
    expect(manageDialogState.title).toContain('编辑更新说明')
    expect(document.body.textContent).toContain('更新说明')
  })
})

/**
 * 阻断项 B-1 回归（2026-12-27 评审）：分页参数必须发 page。
 */
describe('AppVersionView 分页', () => {
  it('超过一页时「加载更多」带 page=2 请求，并把第 2 页追加进来', async () => {
    const page1 = Array.from({ length: 20 }, (_, i) => versionRow({ id: 100 - i, versionName: `1.2.${20 - i}` }))
    const page2 = [versionRow({ id: 1, versionName: '0.9.9' })]
    h.list.mockImplementation((p: { page?: number; size?: number }) => {
      if (p?.size === 200) return Promise.resolve({ list: page1, page: { current: 1, size: 200, total: 21, pageCount: 1 } })
      if (p?.page === 2) return Promise.resolve({ list: page2, page: { current: 2, size: 20, total: 21, pageCount: 2 } })
      return Promise.resolve({ list: page1, page: { current: 1, size: 20, total: 21, pageCount: 2 } })
    })
    h.userList.mockResolvedValue({ list: USERS, page: { current: 1, size: 200, total: USERS.length } })
    useViewMode().setMode('mobile')
    const pinia = createPinia()
    setActivePinia(pinia)
    useSiteStore().basic = { domain: 'web.example.com' } as never
    const page = mount(AppVersionView, { global: { plugins: [pinia] } })
    w = page
    await new Promise((r) => setTimeout(r, 10))

    const btn = page.findAll('button').find((b) => b.text().includes('加载更多'))
    expect(btn).toBeTruthy()
    await btn!.trigger('click')
    await new Promise((r) => setTimeout(r, 10))

    const pageCalls = h.list.mock.calls.filter(([p]) => p?.size === 20)
    expect(pageCalls.length).toBeGreaterThanOrEqual(2)
    expect(pageCalls[1][0]).toEqual({ page: 2, size: 20 })
    expect(page.text()).toContain('0.9.9')
  })

  it('乱序响应：先发后到的请求不得覆盖后发的列表（请求序号守卫）', async () => {
    const oldRow = versionRow({ id: 41, versionName: '8.8.8' })
    const newRow = versionRow({ id: 42, versionName: '9.9.9' })
    const calls: Array<{ p: { page?: number; size?: number }; resolve: (v: unknown) => void }> = []
    h.list.mockImplementation(
      (p: { page?: number; size?: number }) => new Promise((resolve) => calls.push({ p, resolve }))
    )
    h.userList.mockResolvedValue({ list: USERS, page: { current: 1, size: 200, total: USERS.length } })
    useViewMode().setMode('desktop')
    const pinia = createPinia()
    setActivePinia(pinia)
    useSiteStore().basic = { domain: 'web.example.com' } as never
    const page = mount(AppVersionView, { global: { plugins: [pinia] } })
    w = page
    await new Promise((r) => setTimeout(r, 10))

    const first = calls.find((c) => c.p?.size === 20 && c.p?.page === 1)
    expect(first).toBeTruthy()
    page.findComponent(ManageTable).vm.$emit('update:current', 2)
    await new Promise((r) => setTimeout(r, 10))
    const second = calls.find((c) => c.p?.size === 20 && c.p?.page === 2)
    expect(second).toBeTruthy()

    second!.resolve({ list: [newRow], page: { current: 2, size: 20, total: 21, pageCount: 2 } })
    await new Promise((r) => setTimeout(r, 10))
    expect(page.text()).toContain('9.9.9')

    first!.resolve({ list: [oldRow], page: { current: 1, size: 20, total: 21, pageCount: 2 } })
    await new Promise((r) => setTimeout(r, 10))
    expect(page.text()).toContain('9.9.9')
    expect(page.text()).not.toContain('8.8.8')
  })
})