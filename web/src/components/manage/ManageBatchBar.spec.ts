import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import ManageBatchBar from './ManageBatchBar.vue'

describe('ManageBatchBar 批量操作条（设计稿 .batchbar）', () => {
  it('count=0 不渲染整条；count>0 渲染「已选 N 项」+ 默认插槽动作', () => {
    const w0 = mount(ManageBatchBar, { props: { count: 0 }, slots: { default: '<button>批量停用</button>' } })
    expect(w0.find('.jc-batchbar').exists()).toBe(false)

    const w = mount(ManageBatchBar, { props: { count: 3 }, slots: { default: '<button class="act">批量停用</button>' } })
    expect(w.find('.jc-batchbar').exists()).toBe(true)
    expect(w.text()).toContain('已选')
    expect(w.text()).toContain('3')
    expect(w.text()).toContain('项')
    expect(w.find('.act').exists()).toBe(true)
  })

  it('noun 可改量词；clearable=false 不渲染「取消选择」', () => {
    const w = mount(ManageBatchBar, { props: { count: 2, noun: '部', clearable: false } })
    expect(w.text()).toContain('部')
    expect(w.text()).not.toContain('取消选择')
  })

  it('点「取消选择」emit clear', async () => {
    const w = mount(ManageBatchBar, { props: { count: 1 } })
    const btns = w.findAll('button')
    const clear = btns.find((b) => b.text().includes('取消选择'))!
    await clear.trigger('click')
    expect(w.emitted('clear')).toBeTruthy()
  })
})