import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import ManageCard from './ManageCard.vue'

describe('ManageCard 统计卡（设计稿 .tile）', () => {
  it('基础：label/value 渲染，icon 有 tone 类，不传 sparkline/delta 时无折线与 pill', () => {
    const w = mount(ManageCard, { props: { label: '影片总数', value: 1286, icon: 'film', tone: 'purple' } })
    expect(w.classes()).toContain('jc-mcard')
    expect(w.text()).toContain('影片总数')
    expect(w.text()).toContain('1286')
    expect(w.find('.jc-mcard__tint--purple').exists()).toBe(true)
    expect(w.find('.jc-mcard__spark').exists()).toBe(false)
    expect(w.find('.jc-mcard__pill').exists()).toBe(false)
  })

  it('sparkline ≥2 个点 → 画折线（svg.jc-mcard__spark + 线/填充两条 path）；<2 个点不画', () => {
    const w = mount(ManageCard, { props: { label: 'X', value: 1, sparkline: [1, 3, 2, 5] } })
    const svg = w.find('svg.jc-mcard__spark')
    expect(svg.exists()).toBe(true)
    expect(svg.findAll('path').length).toBe(2)
    expect(svg.find('.jc-mcard__spark-line').attributes('d')).toMatch(/^M0\.0 /)
    expect(svg.find('.jc-mcard__spark-fill').attributes('d')).toContain('L76 26')
    const w2 = mount(ManageCard, { props: { label: 'X', value: 1, sparkline: [5] } })
    expect(w2.find('.jc-mcard__spark').exists()).toBe(false)
  })

  it('delta 渲染 pill + 方向类（up / down / neutral）', () => {
    const w = mount(ManageCard, { props: { label: 'X', value: 1, delta: '+8.2% 较昨日', deltaDir: 'up' } })
    const pill = w.find('.jc-mcard__pill')
    expect(pill.exists()).toBe(true)
    expect(pill.text()).toBe('+8.2% 较昨日')
    expect(pill.classes()).toContain('jc-mcard__pill--up')
    const w2 = mount(ManageCard, { props: { label: 'X', value: 1, delta: '-2 条', deltaDir: 'down' } })
    expect(w2.find('.jc-mcard__pill').classes()).toContain('jc-mcard__pill--down')
  })

  it('danger → 数值走危险色类；link → 链接色类；as 传组件（RouterLink 替身）渲染为 a', () => {
    const w = mount(ManageCard, { props: { label: 'X', value: 1, danger: true } })
    expect(w.html()).toContain('var(--jc-danger)')
    const w2 = mount(ManageCard, { props: { label: 'X', value: 1, link: true } })
    expect(w2.html()).toContain('text-link')
    const w3 = mount(ManageCard, { props: { label: 'X', value: 1, as: 'a' } })
    expect(w3.element.tagName).toBe('A')
  })
})