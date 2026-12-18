import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import ManagePageHeader from './ManagePageHeader.vue'

describe('ManagePageHeader 页面级标题（设计稿 .page-head）', () => {
  it('渲染 h1 标题；无 sub / 无 actions 时不渲染多余节点', () => {
    const w = mount(ManagePageHeader, { props: { title: '影片管理' } })
    expect(w.find('.jc-page-head').exists()).toBe(true)
    expect(w.find('h1.jc-page-head__title').text()).toBe('影片管理')
    expect(w.find('.jc-page-head__sub').exists()).toBe(false)
    expect(w.findAll('button')).toHaveLength(0)
  })

  it('sub 文本与 #actions 插槽', () => {
    const w = mount(ManagePageHeader, {
      props: { title: '影片管理', sub: '共 12 部' },
      slots: { actions: '<button type="button" class="x">新增</button>' }
    })
    expect(w.find('.jc-page-head__sub').text()).toBe('共 12 部')
    expect(w.find('button.x').exists()).toBe(true)
  })

  it('#sub 插槽优先于 sub 属性', () => {
    const w = mount(ManagePageHeader, {
      props: { title: '采集源管理', sub: 'fallback' },
      slots: { sub: '<span>健康 3 降级 1</span>' }
    })
    expect(w.find('.jc-page-head__sub').text()).toBe('健康 3 降级 1')
  })
})