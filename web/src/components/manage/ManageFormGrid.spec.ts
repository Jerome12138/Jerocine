import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import ManageFormGrid from './ManageFormGrid.vue'

describe('ManageFormGrid 表单两列栅格（设计稿 .form-grid）', () => {
  it('默认两列：窄屏 1 列 + ≥768 两列', () => {
    const w = mount(ManageFormGrid, { slots: { default: '<div class="f">A</div>' } })
    const cls = w.classes()
    expect(cls).toContain('jc-form-grid')
    expect(cls).toContain('grid-cols-1')
    expect(cls).toContain('md:grid-cols-2')
    expect(cls).not.toContain('lg:grid-cols-3')
    expect(w.find('.f').exists()).toBe(true)
  })

  it('cols=3：md 两列 → lg 三列', () => {
    const w = mount(ManageFormGrid, { props: { cols: 3 } })
    expect(w.classes()).toContain('md:grid-cols-2')
    expect(w.classes()).toContain('lg:grid-cols-3')
  })
})