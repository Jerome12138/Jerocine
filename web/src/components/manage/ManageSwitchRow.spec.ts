import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import ManageSwitchRow from './ManageSwitchRow.vue'

describe('ManageSwitchRow 开关行（设计稿 .switch-row）', () => {
  it('渲染标题 / 说明 / 开关，role=switch 的 aria-checked 跟随 modelValue', () => {
    const w = mount(ManageSwitchRow, { props: { modelValue: true, title: '启用', desc: '立即生效' } })
    const row = w.find('.jc-switch-row')
    expect(row.exists()).toBe(true)
    expect(row.attributes('aria-checked')).toBe('true')
    expect(w.find('.jc-switch-row__title').text()).toBe('启用')
    expect(w.find('.jc-switch-row__desc').text()).toBe('立即生效')
  })

  it('点击整行 emit update:modelValue 翻转值；disabled 不 emit', async () => {
    const w = mount(ManageSwitchRow, { props: { modelValue: false, title: '启用' } })
    await w.find('.jc-switch-row').trigger('click')
    expect(w.emitted('update:modelValue')![0]).toEqual([true])
    const w2 = mount(ManageSwitchRow, { props: { modelValue: false, title: '启用', disabled: true } })
    await w2.find('.jc-switch-row').trigger('click')
    expect(w2.emitted('update:modelValue')).toBeFalsy()
  })
})
