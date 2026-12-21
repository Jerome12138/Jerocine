import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import ManagePageHeader from './ManagePageHeader.vue'

describe('ManagePageHeader 页面头行（标题在顶栏，这里只放副信息与操作）', () => {
  it('不渲染 h1 / 任何标题（页面标题由 ManageHeader 顶栏唯一承载）', () => {
    const w = mount(ManagePageHeader, {
      props: { sub: '共 12 部' },
      slots: { actions: '<button type="button" class="x">新增</button>' }
    })
    expect(w.find('h1').exists()).toBe(false)
    expect(w.find('h2').exists()).toBe(false)
    expect(w.text()).not.toContain('影片管理')
  })

  it('sub 文本与 #actions 插槽', () => {
    const w = mount(ManagePageHeader, {
      props: { sub: '共 12 部' },
      slots: { actions: '<button type="button" class="x">新增</button>' }
    })
    expect(w.find('.jc-page-head__sub').text()).toBe('共 12 部')
    expect(w.find('button.x').exists()).toBe(true)
    expect(w.find('.jc-page-head__actions').exists()).toBe(true)
  })

  it('#sub 插槽优先于 sub 属性', () => {
    const w = mount(ManagePageHeader, {
      props: { sub: 'fallback' },
      slots: { sub: '<span>健康 3 降级 1</span>' }
    })
    expect(w.find('.jc-page-head__sub').text()).toBe('健康 3 降级 1')
  })

  it('既无 sub 也无 #actions 时整个节点不渲染（不占高度）', () => {
    const w = mount(ManagePageHeader)
    expect(w.find('.jc-page-head').exists()).toBe(false)
  })

  it('只有 #actions 也渲染（靠右对齐由 jc-page-head__actions 负责）', () => {
    const w = mount(ManagePageHeader, {
      slots: { actions: '<button type="button" class="x">刷新</button>' }
    })
    expect(w.find('.jc-page-head').exists()).toBe(true)
    expect(w.find('.jc-page-head__sub').exists()).toBe(false)
    expect(w.find('button.x').exists()).toBe(true)
  })
})