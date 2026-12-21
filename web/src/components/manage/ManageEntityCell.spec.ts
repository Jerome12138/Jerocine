import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import ManageEntityCell from './ManageEntityCell.vue'

describe('ManageEntityCell 表格名称单元（设计稿 .tbl .name）', () => {
  it('标题 + 副标渲染；不传 image 不渲染缩略图', () => {
    const w = mount(ManageEntityCell, { props: { title: '深空回响', sub: 'ID 10482' } })
    expect(w.find('.jc-entity__title').text()).toBe('深空回响')
    expect(w.find('.jc-entity__sub').text()).toBe('ID 10482')
    expect(w.find('.jc-entity__thumb').exists()).toBe(false)
  })

  it('传 image 渲染 30px 缩略图容器（BaseImage）；不传 sub 不渲染副标', () => {
    const w = mount(ManageEntityCell, { props: { title: 'A', image: 'c.jpg' } })
    expect(w.find('.jc-entity__thumb').exists()).toBe(true)
    expect(w.find('.jc-entity__sub').exists()).toBe(false)
  })

  it('#sub 插槽可替换副标', () => {
    const w = mount(ManageEntityCell, { props: { title: 'A', sub: 'x' }, slots: { sub: '<em class="my-sub">自定义</em>' } })
    expect(w.find('.my-sub').exists()).toBe(true)
    expect(w.find('.jc-entity__sub').exists()).toBe(false)
  })
})
