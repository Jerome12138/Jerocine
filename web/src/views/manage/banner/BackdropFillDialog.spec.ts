import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import BackdropFillDialog from './BackdropFillDialog.vue'

describe('BackdropFillDialog 回填横图弹窗（可改搜索词/年份）', () => {
  it('默认带影片名/年份；点确认 → confirm { keyword, year }', async () => {
    const w = mount(BackdropFillDialog, { props: { mid: 155858, name: '现在就出发第4季', year: 2026 } })
    expect(w.text()).toContain('现在就出发第4季')
    await w.find('input').setValue('现在就出发 第四季')
    await w.findAll('button').find((b) => b.text().includes('按此搜索词回填'))!.trigger('click')
    expect(w.emitted('confirm')![0]).toEqual([{ keyword: '现在就出发 第四季', year: 2026 }])
  })

  it('年份留空 → 0（后端用影片年份兜底）', async () => {
    const w = mount(BackdropFillDialog, { props: { mid: 1, name: '片' } })
    await w.findAll('button').find((b) => b.text().includes('按此搜索词回填'))!.trigger('click')
    expect(w.emitted('confirm')![0]).toEqual([{ keyword: '片', year: 0 }])
  })
})
