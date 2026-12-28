import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import ManageUserPicker from './ManageUserPicker.vue'

/**
 * ManageUserPicker —— 灰度白名单的用户选择器（2026-12-28，改成下拉 select 形态）。
 *
 * 用户要求：白名单「用 select 组件」展示系统已有用户名，直接选择、可多选、不开放手输。
 * 这里锁：
 * 1. 触发钮是个 select 样式的按钮（placeholder 文案），点开才显示用户复选框；
 * 2. **没有任何让人手输 ID 的文本框**；
 * 3. 勾选/取消回传用户 ID 的字符串（与 app_version.whitelist 落库口径一致）+ 多选；
 * 4. 已选状态回显在触发钮上（显示用户名，不是 ID）。
 */
const USERS = [
  { id: 10001, userName: 'claudebot' },
  { id: 10002, userName: 'yajing' }
]

function trigger(w: ReturnType<typeof mount>) {
  return w.find('button[role="combobox"]')
}

function boxOf(w: ReturnType<typeof mount>, name: string) {
  const label = w.findAll('label').find((l) => l.text().trim() === name)
  expect(label, `应渲染用户「${name}」`).toBeTruthy()
  return label!.find('input[type="checkbox"]')
}

describe('ManageUserPicker 白名单用户选择器（select 形态）', () => {
  it('初始不展开；触发钮是 select 样式按钮，显示「未选（全量可见）」', () => {
    const w = mount(ManageUserPicker, { props: { modelValue: [], users: USERS } })
    expect(trigger(w).exists()).toBe(true)
    expect(trigger(w).text()).toContain('未选（全量可见）')
    expect(w.findAll('input[type="checkbox"]').length).toBe(0)
    // 不开放手输：组件里不应有任何可输入文本的控件
    expect(w.findAll('input[type="text"]').length).toBe(0)
    expect(w.find('textarea').exists()).toBe(false)
  })

  it('点触发钮展开下拉：列出系统已有用户名（复选框）', async () => {
    const w = mount(ManageUserPicker, { props: { modelValue: [], users: USERS } })
    await trigger(w).trigger('click')
    expect(trigger(w).attributes('aria-expanded')).toBe('true')
    expect(w.text()).toContain('claudebot')
    expect(w.text()).toContain('yajing')
    expect(w.findAll('input[type="checkbox"]').length).toBe(2)
    // 展开后也没有手输框
    expect(w.findAll('input[type="text"]').length).toBe(0)
  })

  it('勾选一个用户 → 回传该用户 ID（字符串）', async () => {
    const w = mount(ManageUserPicker, { props: { modelValue: [], users: USERS } })
    await trigger(w).trigger('click')
    await boxOf(w, 'yajing').setValue(true)
    expect(w.emitted('update:modelValue')![0]).toEqual([['10002']])
  })

  it('再勾一个 → 带上已有项（多选，下拉不收起）', async () => {
    const w = mount(ManageUserPicker, { props: { modelValue: ['10001'], users: USERS } })
    await trigger(w).trigger('click')
    await boxOf(w, 'yajing').setValue(true)
    expect(w.emitted('update:modelValue')![0]).toEqual([['10001', '10002']])
    expect(w.find('[role="listbox"]').exists()).toBe(true)
  })

  it('取消勾选 → 从名单里去掉', async () => {
    const w = mount(ManageUserPicker, { props: { modelValue: ['10001', '10002'], users: USERS } })
    await trigger(w).trigger('click')
    await boxOf(w, 'claudebot').setValue(false)
    expect(w.emitted('update:modelValue')![0]).toEqual([['10002']])
  })

  it('触发钮上回显已选用户名（不是 ID）', () => {
    const w = mount(ManageUserPicker, { props: { modelValue: ['10001'], users: USERS } })
    expect(trigger(w).text()).toContain('claudebot')
    expect(trigger(w).text()).not.toContain('10001')
  })

  it('没有可选用户时给提示，不渲染列表', async () => {
    const w = mount(ManageUserPicker, { props: { modelValue: [], users: [] } })
    await trigger(w).trigger('click')
    expect(w.text()).toContain('暂无可选用户')
    expect(w.findAll('input[type="checkbox"]').length).toBe(0)
  })
})