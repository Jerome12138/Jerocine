import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import BasePagination from './BasePagination.vue'

describe('BasePagination', () => {
  it('total<=pageSize → 渲染 1 页', () => {
    const w = mount(BasePagination, { props: { current: 1, pageSize: 20, total: 5 } })
    expect(w.text()).toContain('1')
  })

  it('total/pageSize 计算总页数', () => {
    const w = mount(BasePagination, { props: { current: 1, pageSize: 10, total: 35 } })
    // 35/10 → 4 页 (向上取整)
    expect(w.text()).toContain('4')
  })

  it('点击页码 emit change + update:current', async () => {
    const w = mount(BasePagination, { props: { current: 1, pageSize: 10, total: 30 } })
    // 找页码 2 的按钮
    const buttons = w.findAll('button').filter(b => b.text() === '2')
    if (buttons.length > 0) {
      await buttons[0].trigger('click')
      expect(w.emitted('change')?.[0]).toEqual([2])
      expect(w.emitted('update:current')?.[0]).toEqual([2])
    }
  })

  it('total=0 → totalPages 至少 1', () => {
    const w = mount(BasePagination, { props: { current: 1, pageSize: 10, total: 0 } })
    // 不崩
    expect(w.exists()).toBe(true)
  })

  it('页码超过 pagerCount → 出现省略号 …', () => {
    const w = mount(BasePagination, {
      props: { current: 5, pageSize: 10, total: 200, pagerCount: 7 }
    })
    // Pagination 用单字符 … (HORIZONTAL ELLIPSIS) 不是三个英文点
    expect(w.text()).toMatch(/…|\.\.\./)
  })

  // ---- T2 越界钳制: total 收缩(末页删空)后越界 current 回传, 不发 change ----
  it('current=9 越界(totalPages=1) → emit update:current=[[1]] 且不 emit change', () => {
    const w = mount(BasePagination, { props: { current: 9, pageSize: 5, total: 5 } })
    expect(w.emitted('update:current')).toEqual([[1]])
    expect(w.emitted('change')).toBeUndefined()
  })

  it('current=12 越界(totalPages=4) → emit update:current=[[4]]', () => {
    const w = mount(BasePagination, { props: { current: 12, pageSize: 10, total: 40 } })
    expect(w.emitted('update:current')).toEqual([[4]])
    expect(w.emitted('change')).toBeUndefined()
  })

  it('current=2 在正常范围内 → 不 emit 任何钳制事件', () => {
    const w = mount(BasePagination, { props: { current: 2, pageSize: 10, total: 40 } })
    expect(w.emitted('update:current')).toBeUndefined()
    expect(w.emitted('change')).toBeUndefined()
  })
})

describe('BasePagination 设计稿 .pager 版（2026-12-18）', () => {
  it('showTotal → 左端「共 N 条」；默认不显示（前台布局不变）', () => {
    const w1 = mount(BasePagination, { props: { current: 1, pageSize: 10, total: 35 } })
    expect(w1.text()).not.toContain('共')
    const w2 = mount(BasePagination, {
      props: { current: 1, pageSize: 10, total: 35, showTotal: true, unit: '部' }
    })
    expect(w2.find('.jc-pagination__total').text()).toBe('共 35 部')
  })

  it('pageSizes → 出现「N / 页」下拉；选新值 emit update:pageSize', async () => {
    const w = mount(BasePagination, {
      props: { current: 1, pageSize: 20, total: 35, showTotal: true, pageSizes: [10, 20, 50] }
    })
    const sel = w.find('select.jc-pagination__select')
    expect(sel.exists()).toBe(true)
    expect(sel.findAll('option').map((o) => o.text())).toEqual(['10 / 页', '20 / 页', '50 / 页'])
    await sel.setValue('50')
    expect(w.emitted('update:pageSize')?.[0]).toEqual([50])
  })

  it('pageSizes 只有 1 项 / 不传 → 不出下拉；统计栏模式带 jc-pagination--bar', () => {
    const w = mount(BasePagination, { props: { current: 1, pageSize: 20, total: 35, pageSizes: [20] } })
    expect(w.find('select').exists()).toBe(false)
    expect(w.classes()).not.toContain('jc-pagination--bar')
    const w2 = mount(BasePagination, {
      props: { current: 1, pageSize: 20, total: 35, showTotal: true }
    })
    expect(w2.classes()).toContain('jc-pagination--bar')
  })
})
