import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import ManagePanel from './ManagePanel.vue'

describe('ManagePanel 分区卡壳（设计稿 .panel）', () => {
  it('无 title/desc/actions 时不渲染标题行，只有内容槽', () => {
    const w = mount(ManagePanel, { slots: { default: '<p class="body">内容</p>' } })
    expect(w.find('section.jc-panel').exists()).toBe(true)
    expect(w.find('section.jc-panel > header').exists()).toBe(false)
    expect(w.find('.body').text()).toBe('内容')
  })

  it('title + desc + #actions 走标题行', () => {
    const w = mount(ManagePanel, {
      props: { title: '站点信息', desc: '站名、Logo、SEO 与维护提示' },
      slots: { actions: '<button type="button" class="y">保存</button>', default: '<p>body</p>' }
    })
    expect(w.find('h2.jc-panel__title').text()).toBe('站点信息')
    expect(w.find('.jc-panel__desc').text()).toBe('站名、Logo、SEO 与维护提示')
    expect(w.find('button.y').exists()).toBe(true)
  })

  it('#title 插槽可与 title 并存（状态胶囊等富内容）', () => {
    const w = mount(ManagePanel, {
      props: { title: 'TMDB 横图' },
      slots: { title: '<span class="pill">未配置</span>' }
    })
    expect(w.find('.jc-panel__title').text()).toBe('TMDB 横图')
    expect(w.find('.pill').text()).toBe('未配置')
  })
})