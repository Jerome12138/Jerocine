import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import ManageFormActions from './ManageFormActions.vue'

/**
 * ManageFormActions(§C8#2) — 弹窗/卡片表单 footer 原子(ghost 左钮 + 渐变提交钮)。
 * 用例按 11 处原款视觉锁外观:
 *   - 默认 = 弹窗表单四款原款(justify-end gap-3 + ghost 取消 + gradient submit 保存)
 *   - 短弹窗三款(UserResetPassword/UserForm/RegisterReject) = gap-2 无 pt
 *   - TelemetryResolve = variant primary(非 gradient, 原款差异保留)
 *   - LiveSource/Danmu/TMDB 保存 Key = confirmType button(点击驱动, 非 form @submit)
 *   - DanmuConfig/SiteConfig 卡三处 = sticky(mt-auto 吸底) + confirmDisabled/cancelDisabled
 *   - SiteConfig TMDB 无 Key = cancelText='' 不渲染左钮
 */
describe('ManageFormActions', () => {
  it('默认: justify-end gap-3 + ghost 取消(emit cancel) + gradient submit 提交(emit confirm)', async () => {
    const w = mount(ManageFormActions, { props: { confirmText: '保存' } })
    expect(w.attributes('class')).toContain('justify-end')
    expect(w.attributes('class')).toContain('gap-[var(--jc-space-3)]')
    expect(w.attributes('class')).not.toContain('mt-auto')
    expect(w.attributes('class')).not.toContain('pt-[var(--jc-space-2)]')

    const [cancel, confirm] = w.findAll('button')
    expect(cancel.text()).toBe('取消')
    expect(cancel.classes()).not.toContain('jc-btn-gradient')
    expect(cancel.attributes('type')).toBe('button')
    await cancel.trigger('click')
    expect(w.emitted('cancel')).toHaveLength(1)

    expect(confirm.text()).toContain('保存')
    expect(confirm.classes()).toContain('jc-btn-gradient')
    expect(confirm.attributes('type')).toBe('submit')
    expect(confirm.attributes('disabled')).toBeUndefined()
    await confirm.trigger('click')
    expect(w.emitted('confirm')).toHaveLength(1)
  })

  it('cancelText 定制(重置/清除同走 cancel 事件); 空串=不渲染左钮', async () => {
    const w = mount(ManageFormActions, {
      props: { confirmText: '保存', cancelText: '重置' }
    })
    const [cancel] = w.findAll('button')
    expect(cancel.text()).toBe('重置')
    await cancel.trigger('click')
    expect(w.emitted('cancel')).toHaveLength(1)

    const noCancel = mount(ManageFormActions, {
      props: { confirmText: '保存 Key', cancelText: '' }
    })
    expect(noCancel.findAll('button')).toHaveLength(1)
    expect(noCancel.text()).toContain('保存 Key')
  })

  it('gap=2 短弹窗原款: gap-[var(--jc-space-2)]', () => {
    const w = mount(ManageFormActions, { props: { confirmText: '保存', gap: 2 } })
    expect(w.attributes('class')).toContain('gap-[var(--jc-space-2)]')
    expect(w.attributes('class')).not.toContain('gap-[var(--jc-space-3)]')
  })

  it('pt 上内距原款(弹窗表单四款): pt-[var(--jc-space-2)]', () => {
    const w = mount(ManageFormActions, { props: { confirmText: '保存', pt: true } })
    expect(w.attributes('class')).toContain('pt-[var(--jc-space-2)]')
  })

  it('sticky 吸底原款(卡片长表单三处): mt-auto', () => {
    const w = mount(ManageFormActions, { props: { confirmText: '保存', sticky: true } })
    expect(w.attributes('class')).toContain('mt-auto')
    expect(w.attributes('class')).toContain('justify-end')
  })

  it('busy: 提交钮进 loading(disabled) 且点击不 emit confirm', async () => {
    const w = mount(ManageFormActions, { props: { confirmText: '保存', busy: true } })
    const confirm = w.findAll('button')[1]
    expect(confirm.attributes('disabled')).toBeDefined()
    expect(confirm.find('.jc-btn-spinner').exists()).toBe(true)
    await confirm.trigger('click')
    expect(w.emitted('confirm')).toBeUndefined()
  })

  it('confirmVariant=primary(TelemetryResolve 原款): 非渐变类, primary 实色类', () => {
    const w = mount(ManageFormActions, {
      props: { confirmText: '保存', confirmVariant: 'primary' }
    })
    const confirm = w.findAll('button')[1]
    expect(confirm.classes()).not.toContain('jc-btn-gradient')
    expect(confirm.attributes('data-type')).toBe('primary')
  })

  it('confirmType=button(LiveSource/Danmu/TMDB 三款): 原生 type=button, 点击 emit confirm', async () => {
    const w = mount(ManageFormActions, {
      props: { confirmText: '保存', confirmType: 'button' }
    })
    const confirm = w.findAll('button')[1]
    expect(confirm.attributes('type')).toBe('button')
    await confirm.trigger('click')
    expect(w.emitted('confirm')).toHaveLength(1)
  })

  it('confirmDisabled(SiteConfig loadError 原款)与 cancelDisabled(TMDB 清除原款)', async () => {
    const w = mount(ManageFormActions, {
      props: { confirmText: '保存 Key', cancelText: '清除', confirmDisabled: true, cancelDisabled: true }
    })
    const [cancel, confirm] = w.findAll('button')
    expect(cancel.attributes('disabled')).toBeDefined()
    expect(confirm.attributes('disabled')).toBeDefined()
    await cancel.trigger('click')
    await confirm.trigger('click')
    expect(w.emitted('cancel')).toBeUndefined()
    expect(w.emitted('confirm')).toBeUndefined()
  })
})

describe('ManageFormActions 底部操作卡（设计稿 .sticky-actions）', () => {
  it('bar 形态: 渲染 .jc-form-actions-bar 卡片容器 + 左侧 note + spacer + 两钮', () => {
    const w = mount(ManageFormActions, { props: { confirmText: '保存', cancelText: '重置', bar: true, note: '修改后点击保存生效' } })
    const bar = w.find('.jc-form-actions-bar')
    expect(bar.exists()).toBe(true)
    expect(bar.find('.jc-form-actions-bar__note').text()).toBe('修改后点击保存生效')
    expect(bar.findAll('button').map((b) => b.text())).toEqual(['重置', '保存'])
  })

  it('默认（非 bar）不渲染操作卡容器，保持原按钮行', () => {
    const w = mount(ManageFormActions, { props: { confirmText: '保存' } })
    expect(w.find('.jc-form-actions-bar').exists()).toBe(false)
    expect(w.classes()).toContain('justify-end')
  })
})

describe('ManageFormActions 弹窗底部吸附（dock，2026-12-28）', () => {
  it('dock: 渲染 .jc-form-actions-dock 容器（sticky bottom-0），按钮照旧', () => {
    const w = mount(ManageFormActions, { props: { confirmText: '发布', dock: true } })
    const dock = w.find('.jc-form-actions-dock')
    expect(dock.exists()).toBe(true)
    expect(dock.findAll('button').map((b) => b.text())).toEqual(['取消', '发布'])
    // 不再叠加普通行的 flex justify-end 类（那套没有吸附）
    expect(w.classes()).not.toContain('justify-end')
  })

  it('dock 与 gap=2 可叠加（短弹窗原款间距）', () => {
    const w = mount(ManageFormActions, { props: { confirmText: '确认重置', gap: 2, dock: true } })
    expect(w.find('.jc-form-actions-dock').exists()).toBe(true)
    expect(w.classes()).toContain('gap-[var(--jc-space-2)]')
  })

  it('默认（不传 dock）不会变成吸附条', () => {
    const w = mount(ManageFormActions, { props: { confirmText: '保存' } })
    expect(w.find('.jc-form-actions-dock').exists()).toBe(false)
  })
})

describe('ManageFormActions 吸附条视觉（2026-12-28 用户反馈）', () => {
  it('dock 不加分割线，且按钮距弹窗底边留 16px（bottom 用负的 --jc-space-5 抵消内容区下内距）', async () => {
    const { readFileSync } = await import('node:fs')
    const { fileURLToPath } = await import('node:url')
    const { dirname, resolve } = await import('node:path')
    const here = dirname(fileURLToPath(import.meta.url))
    const src = readFileSync(resolve(here, 'ManageFormActions.vue'), 'utf8')
    const block = src.slice(src.indexOf('.jc-form-actions-dock {'), src.indexOf('</style>'))
    expect(block, 'dock 不应再加 border-top 分割线').not.toContain('border-top')
    expect(block).toContain('bottom: calc(var(--jc-space-5) * -1)')
    expect(block).toContain('padding: var(--jc-space-3) var(--jc-space-5) var(--jc-space-4)')
  })
})
