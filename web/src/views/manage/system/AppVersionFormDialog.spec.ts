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
  await w.find('.jc-user-picker button[role="combobox"]').trigger('click')
}

/** 切换渠道（stable ↔ beta）：点开渠道 ManageSelect → 点选项 */
async function switchChannel(w: ReturnType<typeof mount>, to: 'beta' | 'stable') {
  const from = to === 'beta' ? 'stable' : 'beta'
  const trigger = w.findAll('button[role="combobox"]').find((b) => b.text().includes(from))
  expect(trigger, `应能找到当前渠道 ${from} 的选择器`).toBeTruthy()
  await trigger!.trigger('click')
  const opt = w.findAll('button[role="option"]').find((b) => b.text().includes(to))
  expect(opt, `应能选到渠道 ${to}`).toBeTruthy()
  await opt!.trigger('click')
  await flushPromises()
}

/** 白名单下拉里点某个用户的**整行**（ManageSelect multiple 的选项行，整行可点） */
function boxOf(w: ReturnType<typeof mount>, name: string) {
  const opt = w.findAll('button[role="option"]').find((o) => o.text().trim() === name)
  expect(opt, `应渲染用户「${name}」`).toBeTruthy()
  return opt!
}

/** 提交按钮（文本恰为「发布」；不能用 includes('发布')，渠道选择器文案里也有「发布」） */
function submitBtn(w: ReturnType<typeof mount>) {
  const btn = w.findAll('button').find((b) => b.text().trim() === '发布')
  expect(btn, '应有「发布」按钮').toBeTruthy()
  return btn!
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
    await submitBtn(w).trigger('click')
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
    await submitBtn(w).trigger('click')
    await flushPromises()
    expect(h.create).not.toHaveBeenCalled()
    expect(h.toast).toHaveBeenCalledWith('error', '构建号必须大于当前渠道最大构建号 1234')
  })

  it('合法输入 → 提交带版本号/构建号/白名单（选择器勾选用户名 → ID 字符串数组）', async () => {
    const w = mountDialog()
    await flushPromises()
    // 灰度名单只在 beta（灰度）渠道可选
    await switchChannel(w, 'beta')
    const inputs = textInputs(w)
    await inputs[0]!.setValue('1.1.1')
    await inputs[1]!.setValue('1101')
    await inputs[2]!.setValue('https://web.example.com/filestore/apk/Jerocine-TV-v1.1.1(1101).apk')
    await openPicker(w)
    await boxOf(w, 'claudebot').trigger('click')
    await boxOf(w, 'yajing').trigger('click')

    await submitBtn(w).trigger('click')
    await flushPromises()

    expect(h.create).toHaveBeenCalledWith(
      expect.objectContaining({
        channel: 1,
        versionCode: 1101,
        versionName: '1.1.1',
        apkUrl: 'https://web.example.com/filestore/apk/Jerocine-TV-v1.1.1(1101).apk',
        whitelist: ['10001', '10002'],
        force: false
      }),
      { silent: true }
    )
    expect(w.emitted('confirm')).toBeTruthy()
  })

  // 2026-12-28 用户：全量渠道不能选灰度用户，灰度渠道才可选；说明直接放在渠道下面。
  it('stable（全量）渠道：不渲染灰度白名单选择器；渠道说明是「stable 全量发布；beta 灰度白名单发布」', async () => {
    const w = mountDialog()
    await flushPromises()
    expect(w.find('.jc-user-picker').exists()).toBe(false)
    expect(w.text()).toContain('stable 全量发布；beta 灰度白名单发布')
    // 不再单独占一行提示段落（已并进渠道字段的 hint）
    expect(w.text()).not.toContain('全量渠道对所有客户端可见')
  })

  it('切到 beta（灰度）才出现选择器；再切回 stable 时清空已勾名单', async () => {
    const w = mountDialog()
    await flushPromises()
    await switchChannel(w, 'beta')
    expect(w.find('.jc-user-picker').exists()).toBe(true)
    await openPicker(w)
    await boxOf(w, 'claudebot').trigger('click')
    expect(w.text()).toContain('claudebot')

    await switchChannel(w, 'stable')
    expect(w.find('.jc-user-picker').exists()).toBe(false)
    // 已勾名单被清掉：提交里 whitelist 必为空
    const inputs = textInputs(w)
    await inputs[1]!.setValue('1235')
    await inputs[2]!.setValue('https://x/a.apk')
    await submitBtn(w).trigger('click')
    await flushPromises()
    expect(h.create).toHaveBeenCalledWith(expect.objectContaining({ channel: 0, whitelist: [] }), {
      silent: true
    })
  })

  it('说明文案改成「版本号 + 构建号一起判」（不再只说构建号）', async () => {
    const w = mountDialog()
    await flushPromises()
    expect(w.text()).toContain('版本号 + 构建号一起判')
    expect(w.text()).not.toContain('发现比自己新的')
  })

  it('底部按钮吸底（ManageFormActions dock）', async () => {
    const w = mountDialog()
    await flushPromises()
    expect(w.find('.jc-form-actions-dock').exists()).toBe(true)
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

  it('灰度白名单只有 select 选择器：未展开不渲染选项；展开列出用户名；没有手输 ID 的输入框', async () => {
    const w = mountDialog()
    await flushPromises()
    await switchChannel(w, 'beta')
    expect(w.findAll('button[role="option"]').length).toBe(0) // 下拉未展开
    expect(w.text()).toContain('请选择用户')
    await openPicker(w)
    const opts = w.findAll('button[role="option"]').map((o) => o.text().trim())
    expect(opts).toEqual(['claudebot', 'yajing'])
    // 旧的「例如 7, 9（留空 = 全量）」手输框必须没了
    expect(w.findAll('input').some((i) => (i.attributes('placeholder') ?? '').includes('7, 9'))).toBe(false)
  })

  it('beta 灰度发布必须选至少一个白名单用户 → 不选就拦下并提示', async () => {
    const w = mountDialog()
    await flushPromises()
    await switchChannel(w, 'beta')
    const inputs = textInputs(w)
    await inputs[0]!.setValue('1.1.1')
    await inputs[1]!.setValue('1101')
    await inputs[2]!.setValue('https://x/a.apk')
    await submitBtn(w).trigger('click')
    await flushPromises()
    expect(h.create).not.toHaveBeenCalled()
    expect(h.toast).toHaveBeenCalledWith('error', '灰度发布必须选择至少一个白名单用户')
  })

  it('stable 渠道不勾任何用户 → whitelist 为空数组（= 全量发布）', async () => {
    const w = mountDialog()
    await flushPromises()
    const inputs = textInputs(w)
    await inputs[1]!.setValue('1235')
    await inputs[2]!.setValue('https://x/a.apk')
    await submitBtn(w).trigger('click')
    await flushPromises()
    expect(h.create).toHaveBeenCalledWith(expect.objectContaining({ whitelist: [] }), { silent: true })
  })

  it('没上传/没填安装包 → 不发请求并提示', async () => {
    const w = mountDialog()
    await flushPromises()
    await submitBtn(w).trigger('click')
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

  // 2026-12-29：上传接口现算的 md5 随建版本记录一起提交（安卓端复用已下载缓存包前拿它校验）
  it('上传 APK 拿到 md5 → 提交时带上 md5；手改 apkUrl 后 md5 作废（空串）', async () => {
    const MD5 = '098f6bcd4621d373cade4e832627b4f6'
    const URL = 'https://web.example.com/filestore/apk/Jerocine-TV-v1.2.1(1235).apk'
    h.uploadApk.mockResolvedValue({ url: URL, md5: MD5 })
    const w = mountDialog()
    await flushPromises()

    const fileInput = w.find('input[type="file"]')
    const file = new File([new Uint8Array([1, 2, 3])], 'Jerocine-TV-v1.2.1(1235).apk')
    Object.defineProperty(fileInput.element, 'files', { value: [file], configurable: true })
    await fileInput.trigger('change')
    await flushPromises()

    const inputs = textInputs(w)
    await inputs[1]!.setValue('1235')
    await submitBtn(w).trigger('click')
    await flushPromises()
    expect(h.create).toHaveBeenCalledWith(expect.objectContaining({ apkUrl: URL, md5: MD5 }), { silent: true })

    // 手改 URL 后：上传时算的 md5 已不对应这份文件 → 不再提交
    h.create.mockClear()
    await inputs[2]!.setValue('https://other.example.com/other.apk')
    await submitBtn(w).trigger('click')
    await flushPromises()
    expect(h.create).toHaveBeenCalledWith(expect.objectContaining({ md5: '' }), { silent: true })
  })
})
