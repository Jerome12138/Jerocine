import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import ManageTabs from './ManageTabs.vue'

const TABS = [
  { value: 0, label: '待补采' },
  { value: 1, label: '已处理' },
  { value: -1, label: '全部' }
]

describe('ManageTabs 页签', () => {
  it('渲染 tabs 数量, 容器 role=tablist', () => {
    const w = mount(ManageTabs, { props: { modelValue: 0, tabs: TABS } })
    expect(w.findAll('[role="tab"]')).toHaveLength(3)
    expect(w.find('[role="tablist"]').exists()).toBe(true)
  })

  it('点击第 2 项 → emit update:modelValue 原类型值', async () => {
    const w = mount(ManageTabs, { props: { modelValue: 0, tabs: TABS } })
    await w.findAll('[role="tab"]')[1]!.trigger('click')
    expect(w.emitted('update:modelValue')![0]).toEqual([1])
  })

  it('active 项 aria-selected=true, 其余 false', () => {
    const w = mount(ManageTabs, { props: { modelValue: 1, tabs: TABS } })
    const tabs = w.findAll('[role="tab"]')
    expect(tabs[1]!.attributes('aria-selected')).toBe('true')
    expect(tabs[0]!.attributes('aria-selected')).toBe('false')
    expect(tabs[2]!.attributes('aria-selected')).toBe('false')
  })

  it('恒有 data-focusable=true (TV 遥控聚焦)', () => {
    const w = mount(ManageTabs, { props: { modelValue: 0, tabs: TABS } })
    for (const t of w.findAll('[role="tab"]')) {
      expect(t.attributes('data-focusable')).toBe('true')
    }
  })

  it('variant=underline → 容器类含 jc-tabs--underline, active 项含 jc-tab--active', () => {
    const w = mount(ManageTabs, { props: { modelValue: 1, tabs: TABS, variant: 'underline' } })
    expect(w.find('[role="tablist"]').classes()).toContain('jc-tabs--underline')
    expect(w.findAll('[role="tab"]')[1]!.classes()).toContain('jc-tab--active')
  })

  it('segment 态(默认): 圆角矩形分段（非胶囊）—— 容器 jc-segment + bg-elevated + rounded-md; 选中 bg-surface+shadow+text-primary; 未选 text-secondary', () => {
    const w = mount(ManageTabs, { props: { modelValue: 0, tabs: TABS } })
    const list = w.find('[role="tablist"]')
    expect(list.classes()).not.toContain('jc-tabs--underline')
    expect(list.classes()).toContain('jc-segment')
    expect(list.classes()).toContain('bg-elevated')
    expect(list.classes()).toContain('rounded-[var(--jc-radius-md)]')
    expect(list.classes()).not.toContain('rounded-full')
    const btns = w.findAll('[role="tab"]')
    expect(btns[0]!.classes()).toContain('bg-surface')
    expect(btns[0]!.classes()).toContain('shadow')
    expect(btns[0]!.classes()).toContain('text-primary')
    expect(btns[0]!.classes()).toContain('rounded-[var(--jc-radius-sm)]')
    expect(btns[1]!.classes()).toContain('text-secondary')
    expect(btns[1]!.classes()).not.toContain('bg-surface')
  })

  it('variant="segment" 显式传入与默认一致', () => {
    const w = mount(ManageTabs, { props: { modelValue: 0, tabs: TABS, variant: 'segment' } })
    expect(w.find('[role="tablist"]').classes()).toContain('jc-segment')
    expect(w.findAll('[role="tab"]')[0]!.classes()).toContain('bg-surface')
  })

  it('count > 0 渲染数字徽标, 无 count 不渲染', () => {
    const w = mount(ManageTabs, {
      props: { modelValue: 0, tabs: [{ value: 0, label: '待补采', count: 5 }, { value: 1, label: '已处理' }] }
    })
    const first = w.findAll('[role="tab"]')[0]!
    expect(first.text()).toContain('5')
    expect(first.find('.jc-tabs__count').exists()).toBe(true)
    expect(w.findAll('[role="tab"]')[1]!.find('.jc-tabs__count').exists()).toBe(false)
  })
  it('variant="chip"（设计稿 .chip）: 容器 jc-chips；选中项 jc-chip--on；计数显示为数字', () => {
    const w = mount(ManageTabs, {
      props: { modelValue: 0, tabs: [{ value: 0, label: '健康', count: 3 }, { value: 1, label: '降级', count: 1 }], variant: 'chip' }
    })
    const list = w.find('[role="tablist"]')
    expect(list.classes()).toContain('jc-chips')
    const btns = w.findAll('[role="tab"]')
    expect(btns[0]!.classes()).toContain('jc-chip')
    expect(btns[0]!.classes()).toContain('jc-chip--on')
    expect(btns[1]!.classes()).not.toContain('jc-chip--on')
    expect(btns[0]!.text()).toContain('3')
    expect(w.find('.jc-tabs__count').exists()).toBe(true)
  })

  it('segment 容器高度 = --jc-ctrl-h（与同行按钮/输入框同高）：容器 h-[var(--jc-ctrl-h)]，项 h-full（不再 min-h 撑高）', () => {
    const w = mount(ManageTabs, { props: { modelValue: 0, tabs: TABS } })
    const list = w.find('[role="tablist"]')
    expect(list.classes()).toContain('h-[var(--jc-ctrl-h)]')
    const btn = w.findAll('[role="tab"]')[0]!
    expect(btn.classes()).toContain('h-full')
    expect(btn.classes()).not.toContain('min-h-[var(--jc-ctrl-h)]')
  })

})
