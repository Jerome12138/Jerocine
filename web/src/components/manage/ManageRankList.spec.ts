import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import ManageRankList from './ManageRankList.vue'

const STUBS = { RouterLink: { props: ['to'], template: '<a class="rl"><slot /></a>' } }

describe('ManageRankList 排行行（设计稿 .rank-row）', () => {
  it('渲染序号 1..N + 名称 + 值；空数组显示空态文案', () => {
    const w = mount(ManageRankList, {
      props: { items: [{ name: '深空回响', value: 8921 }, { name: '潮汐之上', value: 6204 }] },
      global: { stubs: STUBS }
    })
    const rows = w.findAll('.jc-rank__row')
    expect(rows.length).toBe(2)
    expect(rows[0]!.find('.jc-rank__n').text()).toBe('1')
    expect(rows[0]!.find('.jc-rank__nm').text()).toBe('深空回响')
    expect(rows[0]!.find('.jc-rank__v').text()).toBe('8921')

    const empty = mount(ManageRankList, { props: { items: [], emptyText: '暂无错误' } })
    expect(empty.text()).toContain('暂无错误')
    expect(empty.find('.jc-rank__row').exists()).toBe(false)
  })

  it('有 to 的行渲染成 RouterLink（带 to）；无 to 渲染 div', () => {
    const w = mount(ManageRankList, {
      props: { items: [{ name: 'A', value: 1, to: '/filmDetail?link=1' }, { name: 'B', value: 2 }] },
      global: { stubs: STUBS }
    })
    const rows = w.findAll('.jc-rank__row')
    expect(rows[0]!.element.tagName).toBe('A')
    expect(rows[1]!.element.tagName).toBe('DIV')
  })

  it('传 cover 渲染封面（40px 容器）；不传 cover 无封面列', () => {
    const w = mount(ManageRankList, {
      props: { items: [{ name: 'A', cover: 'c.jpg' }, { name: 'B' }] },
      global: { stubs: STUBS }
    })
    expect(w.findAll('.jc-rank__cover').length).toBe(1)
  })
})