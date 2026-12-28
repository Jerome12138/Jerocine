import { describe, it, expect, beforeEach, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import AppVersionChangelogDialog from './AppVersionChangelogDialog.vue'

const h = vi.hoisted(() => ({
  updateChangelog: vi.fn(),
  toast: vi.fn()
}))

vi.mock('@/api', () => ({ manageApi: { appVersion: { updateChangelog: h.updateChangelog } } }))
vi.mock('@/api/http', () => ({ toast: h.toast }))

const ROW = {
  id: 5,
  channel: 0,
  versionCode: 1234,
  versionName: '1.2.0',
  apkUrl: 'https://x/a.apk',
  changelog: '旧说明',
  force: false,
  whitelist: [],
  active: true,
  createdAt: 1
}

/**
 * 已发布版本不能删除 → 只允许「编辑更新说明」（2026-12-28）。
 * 弹窗只改 changelog（不带其它字段），回车提交走 PATCH /manage/app-versions/:id。
 */
describe('AppVersionChangelogDialog 编辑更新说明', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    h.updateChangelog.mockResolvedValue(undefined)
  })

  it('回显当前更新说明；点保存 → 调 updateChangelog(id, 新说明) 并 emit confirm', async () => {
    const w = mount(AppVersionChangelogDialog, { props: { row: ROW as never } })
    const ta = w.find('textarea')
    expect((ta.element as HTMLTextAreaElement).value).toBe('旧说明')
    await ta.setValue('  新说明  ')
    await w.findAll('button').find((b) => b.text().includes('保存'))!.trigger('click')
    await flushPromises()
    expect(h.updateChangelog).toHaveBeenCalledWith(5, '新说明', { silent: true })
    expect(w.emitted('confirm')![0]![0]).toEqual({ changelog: '新说明' })
  })

  it('点「取消」→ emit cancel，不调接口', async () => {
    const w = mount(AppVersionChangelogDialog, { props: { row: ROW as never } })
    await w.findAll('button').find((b) => b.text() === '取消')!.trigger('click')
    expect(w.emitted('cancel')).toBeTruthy()
    expect(h.updateChangelog).not.toHaveBeenCalled()
  })
})