import { describe, it, expect, beforeEach, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import DanmuConfigCard from './DanmuConfigCard.vue'

const h = vi.hoisted(() => ({
  getDanmuConfig: vi.fn(),
  saveDanmuConfig: vi.fn(),
  toast: vi.fn()
}))

vi.mock('@/api', () => ({
  manageApi: {
    danmu: {
      getDanmuConfig: h.getDanmuConfig,
      saveDanmuConfig: h.saveDanmuConfig
    }
  }
}))

vi.mock('@/api/http', () => ({ toast: h.toast }))

function resp(enabled: number) {
  return { enabled }
}

async function mountCard() {
  const w = mount(DanmuConfigCard)
  await new Promise((r) => setTimeout(r, 10))
  return w
}

describe('DanmuConfigCard 弹幕服务卡', () => {
  beforeEach(() => {
    h.getDanmuConfig.mockReset()
    h.saveDanmuConfig.mockReset()
    h.toast.mockReset()
    h.getDanmuConfig.mockResolvedValue(resp(0))
  })

  it('默认不启用: 总开关文案; 只有总开关(无平台白名单勾选项); 旧「分段点播」失实文案不再出现', async () => {
    const w = await mountCard()
    const text = w.text()
    expect(text).toContain('未启用（默认）')
    expect(text).not.toContain('分段点播')
    // 平台白名单已删除（无效设置项）: 卡片内不再有 checkbox / 平台码
    expect(w.findAll('input[type="checkbox"]').length).toBe(0)
    expect(text).not.toContain('bilibili')
    expect(text).not.toContain('开放平台')
  })

  it('GET 失败: 不渲染可编辑表单(防误存默认值全局关停), 重试成功后恢复', async () => {
    h.getDanmuConfig.mockRejectedValueOnce(new Error('boom'))
    const w = await mountCard()
    expect(w.text()).toContain('读取失败')
    // 错误态下无开关、无保存按钮
    expect(w.find('button[role="switch"]').exists()).toBe(false)
    expect(w.findAll('button').some((b) => b.text() === '保存')).toBe(false)
    // 重试恢复
    await w.findAll('button').find((b) => b.text() === '重试')!.trigger('click')
    await new Promise((r) => setTimeout(r, 10))
    expect(w.find('button[role="switch"]').exists()).toBe(true)
  })

  it('开启后保存: payload 只有 enabled=1, 响应回填 + success toast', async () => {
    h.saveDanmuConfig.mockResolvedValue(resp(1))
    const w = await mountCard()
    await w.find('button[role="switch"]').trigger('click')
    await w.findAll('button').find((b) => b.text() === '保存')!.trigger('click')
    await new Promise((r) => setTimeout(r, 10))
    expect(h.saveDanmuConfig).toHaveBeenCalledWith({ enabled: 1 }, { silent: true })
    expect(h.toast).toHaveBeenCalledWith('success', expect.stringContaining('已保存'))
    // 回填后开关为开
    expect(w.find('button[role="switch"]').attributes('aria-checked')).toBe('true')
  })

  it('保存失败: error toast 且 submitting 复位(按钮不再 loading)', async () => {
    h.saveDanmuConfig.mockRejectedValueOnce(new Error('db down'))
    const w = await mountCard()
    await w.find('button[role="switch"]').trigger('click')
    await w.findAll('button').find((b) => b.text() === '保存')!.trigger('click')
    await new Promise((r) => setTimeout(r, 10))
    expect(h.toast).toHaveBeenCalledWith('error', 'db down')
    const save = w.findAll('button').find((b) => b.text() === '保存')!
    expect(save.attributes('disabled')).toBeUndefined()
  })

  it('默认关闭时保存 enabled:0 直接放行', async () => {
    h.saveDanmuConfig.mockResolvedValue(resp(0))
    const w = await mountCard()
    await w.findAll('button').find((b) => b.text() === '保存')!.trigger('click')
    await new Promise((r) => setTimeout(r, 10))
    expect(h.saveDanmuConfig).toHaveBeenCalledWith({ enabled: 0 }, { silent: true })
  })

  it('重置: 只重拉本卡配置(getDanmuConfig), 不发保存请求', async () => {
    const w = await mountCard()
    expect(h.getDanmuConfig).toHaveBeenCalledTimes(1)
    await w.findAll('button').find((b) => b.text() === '重置')!.trigger('click')
    await new Promise((r) => setTimeout(r, 10))
    expect(h.getDanmuConfig).toHaveBeenCalledTimes(2)
    expect(h.saveDanmuConfig).not.toHaveBeenCalled()
  })
})
