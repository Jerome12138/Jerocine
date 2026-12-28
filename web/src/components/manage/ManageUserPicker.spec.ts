import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import ManageUserPicker from './ManageUserPicker.vue'

/**
 * ManageUserPicker —— 灰度白名单的用户选择器（2026-12-28，改成下拉 select 形态）。
 *
 * 2026-12-28 二改：展开方向 / 多选交互（整行可点）/ 选中态 UI 全部收进 ManageSelect 本体
 * （业内 select 组件的常规做法），这里只剩一层薄封装。所以本 spec 只锁封装语义：
 * 1. 触发钮是 select 样式按钮（placeholder 文案），点开才显示选项；
 * 2. **没有任何让人手输 ID 的文本框**；
 * 3. 点选项行（整行，不是只能点小方块）→ 回传用户 ID 的字符串数组（与 app_version.whitelist 一致）+ 多选不收起；
 * 4. 已选状态回显在触发钮上（显示用户名，不是 ID）；
 * 5. size / emptyText / placeholder / disabled 透传给 ManageSelect。
 * 展开方向（含弹窗内向上展开）的断言在 ManageSelect.spec.ts 里。
 */
const USERS = [
  { id: 10001, userName: 'claudebot' },
  { id: 10002, userName: 'yajing' }
]

function trigger(w: ReturnType<typeof mount>) {
  return w.find('button[role="combobox"]')
}

function optionOf(w: ReturnType<typeof mount>, name: string) {
  const opt = w.findAll('button[role="option"]').find((o) => o.text().trim() === name)
  expect(opt, `应渲染用户「${name}」`).toBeTruthy()
  return opt!
}

describe('ManageUserPicker 白名单用户选择器（select 形态）', () => {
  it('初始不展开；触发钮是 select 样式按钮，显示占位文案；没有手输框', () => {
    const w = mount(ManageUserPicker, { props: { modelValue: [], users: USERS } })
    expect(trigger(w).exists()).toBe(true)
    expect(trigger(w).text()).toContain('请选择用户')
    expect(w.findAll('[role="option"]').length).toBe(0)
    // 不开放手输：组件里不应有任何可输入文本的控件
    expect(w.findAll('input[type="text"]').length).toBe(0)
    expect(w.find('textarea').exists()).toBe(false)
  })

  it('点触发钮展开下拉：列出系统已有用户名；是多选（aria-multiselectable）', async () => {
    const w = mount(ManageUserPicker, { props: { modelValue: [], users: USERS } })
    await trigger(w).trigger('click')
    expect(trigger(w).attributes('aria-expanded')).toBe('true')
    const opts = w.findAll('[role="option"]')
    expect(opts.map((o) => o.text().trim())).toEqual(['claudebot', 'yajing'])
    expect(w.find('[role="listbox"]').attributes('aria-multiselectable')).toBe('true')
    // 展开后也没有手输框
    expect(w.findAll('input[type="text"]').length).toBe(0)
  })

  it('点选项整行（不是只能点小方块）→ 回传该用户 ID（字符串）', async () => {
    const w = mount(ManageUserPicker, { props: { modelValue: [], users: USERS } })
    await trigger(w).trigger('click')
    await optionOf(w, 'yajing').trigger('click')
    expect(w.emitted('update:modelValue')![0]).toEqual([['10002']])
  })

  it('再点一个 → 带上已有项（多选，下拉不收起）', async () => {
    const w = mount(ManageUserPicker, { props: { modelValue: ['10001'], users: USERS } })
    await trigger(w).trigger('click')
    await optionOf(w, 'yajing').trigger('click')
    expect(w.emitted('update:modelValue')![0]).toEqual([['10001', '10002']])
    expect(w.find('[role="listbox"]').exists()).toBe(true)
  })

  it('再点已选项 → 取消勾选（从名单里去掉）', async () => {
    const w = mount(ManageUserPicker, { props: { modelValue: ['10001', '10002'], users: USERS } })
    await trigger(w).trigger('click')
    await optionOf(w, 'claudebot').trigger('click')
    expect(w.emitted('update:modelValue')![0]).toEqual([['10002']])
  })

  it('触发钮上回显已选用户名（不是 ID）', () => {
    const w = mount(ManageUserPicker, { props: { modelValue: ['10001'], users: USERS } })
    expect(trigger(w).text()).toContain('claudebot')
    expect(trigger(w).text()).not.toContain('10001')
  })

  it('没有可选用户时给提示（emptyText 透传），不渲染选项', async () => {
    const w = mount(ManageUserPicker, { props: { modelValue: [], users: [] } })
    await trigger(w).trigger('click')
    expect(w.text()).toContain('暂无可选用户')
    expect(w.findAll('[role="option"]').length).toBe(0)
  })

  it('字号/尺寸档与 ManageSelect 同源（size 透传）：触发钮与选项都走 --jc-ctrl-* 令牌', async () => {
    const w = mount(ManageUserPicker, { props: { modelValue: [], users: USERS } })
    expect(trigger(w).classes()).toContain('text-[length:var(--jc-ctrl-fs)]')
    await trigger(w).trigger('click')
    for (const it of w.findAll('[role="option"]')) {
      expect(it.classes()).toContain('text-[length:var(--jc-ctrl-fs)]')
    }

    const sm = mount(ManageUserPicker, { props: { modelValue: [], users: USERS, size: 'sm' } })
    expect(trigger(sm).classes()).toContain('h-[var(--jc-ctrl-h-sm)]')
    expect(trigger(sm).classes()).toContain('text-[length:var(--jc-ctrl-fs-sm)]')
    const lg = mount(ManageUserPicker, { props: { modelValue: [], users: USERS, size: 'lg' } })
    expect(trigger(lg).classes()).toContain('h-[var(--jc-ctrl-h-lg)]')
    expect(trigger(lg).classes()).toContain('text-[length:var(--jc-ctrl-fs-lg)]')
  })

  it('placeholder 可覆盖（默认「请选择用户」）', () => {
    const w = mount(ManageUserPicker, {
      props: { modelValue: [], users: USERS, placeholder: '选人' }
    })
    expect(trigger(w).text()).toContain('选人')
  })
})
