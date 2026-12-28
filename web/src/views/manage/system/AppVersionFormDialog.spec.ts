import { describe, it, expect, beforeEach, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import AppVersionFormDialog from './AppVersionFormDialog.vue'
import { useSiteStore } from '@/stores/site'

const h = vi.hoisted(() => ({
  list: vi.fn(),
  create: vi.fn(),
  uploadApk: vi.fn(),
  toast: vi.fn()
}))

vi.mock('@/api', () => ({
  manageApi: { appVersion: { list: h.list, create: h.create, uploadApk: h.uploadApk } }
}))

vi.mock('@/api/http', () => ({ toast: h.toast }))

const USERS = [
  { id: 10001, userName: 'claudebot' },
  { id: 10002, userName: 'yajing' }
]

const ROWS = [
  { id: 1, channel: 0, versionCode: 1208, versionName: '1.2.0', apkUrl: 'https://x/a.apk' },
  { id: 2, channel: 0, versionCode: 1234, versionName: '1.2.0', apkUrl: 'https://x/b.apk' },
  { id: 3, channel: 1, versionCode: 1100, versionName: '1.1.0', apkUrl: 'https://x/c.apk' }
]

function mountDialog(users = USERS) {
  setActivePinia(createPinia())
  useSiteStore().basic = { domain: 'web.example.com' } as never
  return mount(AppVersionFormDialog, { props: { users } })
}

/** 第 n 个文本输入（排除 checkbox / file） */
function textInputs(w: ReturnType<typeof mount>) {
  return w.findAll('input').filter((i) => i.attributes('type') !== 'checkbox' && i.attributes('type') !== 'file')
}

async function openPicker(w: ReturnType<typeof mount>) {
  await w.find('.jc-user-picker__trigger').trigger('click')
}

function boxOf(w: ReturnType<typeof mount>, name: string) {
  // ManageFormField 的 label 包住整块内容 → 用「文本精确等于用户名」找 ManageCheckbox 的 label
  const label = w.findAll('label').find((l) => l.text().trim() === name)
  expect(label, `应渲染用户「${name}」`).toBeTruthy()
  return label!.find('input[type="checkbox"]')
}

/**
 * 管理端 APK 版本页 · 新增版本弹窗（2026-12-28 改版）。
 *
 * 用户改版口径：
 *   - 叫法：versionName →「版本号」，versionCode →「构建号」；
 *   - 布局：渠道 + 强制更新 一行（强制更新在渠道右侧）；版本号 + 构建号 一行（版本号在左）；
 *   - 版本号自动 = 当前渠道最新版本号 +1（最后一段数字 +1）；无「+1 按钮」；
 *   - 限制：版本号不能小于当前渠道版本；构建号必须大于当前渠道版本；
 *   - 灰度白名单用 select 选择器（下拉多选，用户名），不开放手输。
 */
describe('AppVersionFormDialog 新增版本弹窗', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    h.list.mockResolvedValue({ list: ROWS, page: { current: 1, size: 200, total: 3 } })
    h.create.mockResolvedValue({ id: 9 })
  })

  it('字段改叫「版本号」「构建号」；没有「填最大值+1」按钮', async () => {
    const w = mountDialog()
    await flushPromises()
    expect(w.text()).toContain('版本号')
    expect(w.text()).toContain('构建号（versionCode）')
    expect(w.findAll('button').some((b) => b.text().includes('填最大值+1'))).toBe(false)
  })

  it('布局：第一行 渠道 + 强制更新（强制更新在右侧）；第二行 版本号(左) + 构建号(右)', async () => {
    const w = mountDialog()
    await flushPromises()
    const grids = w.findAll('.jc-form-grid')
    expect(grids.length).toBeGreaterThanOrEqual(2)
    const row1 = grids[0]!.text()
    expect(row1).toContain('渠道')
    expect(row1).toContain('强制更新')
    expect(row1.indexOf('渠道')).toBeLessThan(row1.indexOf('强制更新'))
    const row2 = grids[1]!.text()
    expect(row2).toContain('版本号')
    expect(row2).toContain('构建号（versionCode）')
    expect(row2.indexOf('版本号')).toBeLessThan(row2.indexOf('构建号'))
  })

  it('版本号自动按当前渠道最新版本号 +1（最后一段数字 +1）：1.2.0 → 1.2.1', async () => {
    const w = mountDialog()
    await flushPromises()
    const inputs = textInputs(w)
    // 顺序：版本号、构建号、安装包 URL
    expect((inputs[0]!.element as HTMLInputElement).value).toBe('1.2.1')
    expect(w.text()).toContain('当前渠道版本 1.2.0')
    expect(w.text()).toContain('当前渠道最大构建号 1234')
  })

  it('版本号不能小于当前渠道版本 → 拦下并提示', async () => {
    const w = mountDialog()
    await flushPromises()
    const inputs = textInputs(w)
    await inputs[0]!.setValue('1.1.9')
    await inputs[1]!.setValue('1235')
    await inputs[2]!.setValue('https://x/a.apk')
    await w.findAll('button').find((b) => b.text().includes('发布'))!.trigger('click')
    await flushPromises()
    expect(h.create).not.toHaveBeenCalled()
    expect(h.toast).toHaveBeenCalledWith('error', '版本号不能小于当前渠道版本 1.2.0')
  })

  it('构建号必须大于当前渠道最大构建号 → 拦下并提示', async () => {
    const w = mountDialog()
    await flushPromises()
    const inputs = textInputs(w)
    await inputs[0]!.setValue('1.2.1')
    await inputs[1]!.setValue('1234')
    await inputs[2]!.setValue('https://x/a.apk')
    await w.findAll('button').find((b) => b.text().includes('发布'))!.trigger('click')
    await flushPromises()
    expect(h.create).not.toHaveBeenCalled()
    expect(h.toast).toHaveBeenCalledWith('error', '构建号必须大于当前渠道最大构建号 1234')
  })

  it('合法输入 → 提交带版本号/构建号/白名单（选择器勾选用户名 → ID 字符串数组）', async () => {
    const w = mountDialog()
    await flushPromises()
    const inputs = textInputs(w)
    await inputs[0]!.setValue('1.2.1')
    await inputs[1]!.setValue('1235')
    await inputs[2]!.setValue('https://web.example.com/filestore/apk/Jerocine-TV-v1.2.1(1235).apk')
    await openPicker(w)
    await boxOf(w, 'claudebot').setValue(true)
    await boxOf(w, 'yajing').setValue(true)

    await w.findAll('button').find((b) => b.text().includes('发布'))!.trigger('click')
    await flushPromises()

    expect(h.create).toHaveBeenCalledWith(
      expect.objectContaining({
        channel: 0,
        versionCode: 1235,
        versionName: '1.2.1',
        apkUrl: 'https://web.example.com/filestore/apk/Jerocine-TV-v1.2.1(1235).apk',
        whitelist: ['10001', '10002'],
        force: false
      }),
      { silent: true }
    )
    expect(w.emitted('confirm')).toBeTruthy()
  })

  it('切换渠道 → 重新按该渠道最大版本自动填版本号（beta 1.1.0 → 1.1.1）且也能选白名单', async () => {
    const w = mountDialog()
    await flushPromises()
    // 渠道选择器是 ManageSelect（combobox），点开选 beta
    const selectTrigger = w.findAll('button[role="combobox"]').find((b) => b.text().includes('stable'))
    expect(selectTrigger).toBeTruthy()
    await selectTrigger!.trigger('click')
    const opt = w.findAll('button[role="option"]').find((b) => b.text().includes('beta'))
    expect(opt).toBeTruthy()
    await opt!.trigger('click')
    await flushPromises()
    expect(w.text()).toContain('当前渠道版本 1.1.0')
    const inputs = textInputs(w)
    expect((inputs[0]!.element as HTMLInputElement).value).toBe('1.1.1')
    expect(w.text()).toContain('当前渠道最大构建号 1100')
    // beta 也能用白名单选择器
    expect(w.find('button[role="combobox"][aria-haspopup="listbox"]').exists()).toBe(true)
  })

  it('灰度白名单只有 select 选择器：未展开不渲染复选框；展开列出用户名；没有手输 ID 的输入框', async () => {
    const w = mountDialog()
    await flushPromises()
    expect(w.findAll('input[type="checkbox"]').length).toBe(0) // 下拉未展开
    expect(w.text()).toContain('未选（全量可见）')
    await openPicker(w)
    expect(w.text()).toContain('claudebot')
    expect(w.text()).toContain('yajing')
    expect(w.findAll('input[type="checkbox"]').length).toBe(2)
    // 旧的「例如 7, 9（留空 = 全量）」手输框必须没了
    expect(w.findAll('input').some((i) => (i.attributes('placeholder') ?? '').includes('7, 9'))).toBe(false)
  })

  it('不勾任何用户 → whitelist 为空数组（= 全量可见）', async () => {
    const w = mountDialog()
    await flushPromises()
    const inputs = textInputs(w)
    await inputs[1]!.setValue('1235')
    await inputs[2]!.setValue('https://x/a.apk')
    await w.findAll('button').find((b) => b.text().includes('发布'))!.trigger('click')
    await flushPromises()
    expect(h.create).toHaveBeenCalledWith(expect.objectContaining({ whitelist: [] }), { silent: true })
  })

  it('没上传/没填安装包 → 不发请求并提示', async () => {
    const w = mountDialog()
    await flushPromises()
    await w.findAll('button').find((b) => b.text().includes('发布'))!.trigger('click')
    await flushPromises()
    expect(h.create).not.toHaveBeenCalled()
    expect(h.toast).toHaveBeenCalledWith('error', '请先上传安装包')
  })

  it('点「取消」→ emit cancel（不提交）', async () => {
    const w = mountDialog()
    await flushPromises()
    await w.findAll('button').find((b) => b.text() === '取消')!.trigger('click')
    expect(w.emitted('cancel')).toBeTruthy()
    expect(h.create).not.toHaveBeenCalled()
  })
})