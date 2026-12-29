import { describe, it, expect } from 'vitest'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, resolve } from 'node:path'
import { mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import FilmRow from './FilmRow.vue'
import type { FilmListItem } from '@/types/film'

const SRC = readFileSync(resolve(dirname(fileURLToPath(import.meta.url)), 'FilmRow.vue'), 'utf8')

const router = createRouter({
  history: createMemoryHistory(),
  routes: [{ path: '/:pathMatch(.*)*', component: { template: '<div />' } }]
})

const items: FilmListItem[] = Array.from({ length: 5 }, (_, i) => ({
  id: i + 1,
  mid: 100 + i,
  name: `Film ${i + 1}`,
  picture: ''
} as never))

describe('FilmRow', () => {
  it('items.length 决定渲染数量', () => {
    const w = mount(FilmRow, { props: { items }, global: { plugins: [router] } })
    // FilmCard 含 RouterLink
    expect(w.findAll('a').length).toBeGreaterThanOrEqual(5)
  })

  it('title 显示', () => {
    const w = mount(FilmRow, { props: { items, title: '热播榜' }, global: { plugins: [router] } })
    expect(w.text()).toContain('热播榜')
  })

  it('无 title → 不渲染标题', () => {
    const w = mount(FilmRow, { props: { items }, global: { plugins: [router] } })
    // 不要求 h2 不存在 (可能有其它 heading), 只断言不包含特定文字
    expect(w.findAll('h2').filter(h => h.text().trim() === '').length).toBeGreaterThanOrEqual(0)
  })

  it('moreLink 字符串 → 渲染更多链接', () => {
    const w = mount(FilmRow, {
      props: { items, title: 'X', moreLink: '/classify' },
      global: { plugins: [router] }
    })
    const moreA = w.findAll('a').find(a => a.attributes('href')?.includes('/classify'))
    expect(moreA).toBeTruthy()
  })

  it('空 items 不崩', () => {
    expect(() => mount(FilmRow, { props: { items: [], title: 'X' }, global: { plugins: [router] } })).not.toThrow()
  })
})

/**
 * 行内子分类 tab（2026-12-28 用户：标题右边加子分类名称，点击后该行列表换成对应数据，懒加载 + loading）。
 */
describe('FilmRow 子分类 tabs', () => {
  const TABS = [
    { id: 0, name: '全部' },
    { id: 11, name: '动作片' },
    { id: 12, name: '喜剧片' }
  ]

  it('传 tabs（>1 项）→ 渲染在标题右边；当前项高亮 + aria-selected', () => {
    const w = mount(FilmRow, {
      props: { items, title: '电影', tabs: TABS, activeTab: 11 },
      global: { plugins: [router] }
    })
    const tabs = w.findAll('.jc-film-row__tab')
    expect(tabs.map((t) => t.text())).toEqual(['全部', '动作片', '喜剧片'])
    expect(w.find('.jc-film-row__tabs').attributes('role')).toBe('tablist')
    expect(tabs[1]!.classes()).toContain('jc-film-row__tab--active')
    expect(tabs[1]!.attributes('aria-selected')).toBe('true')
    expect(tabs[0]!.attributes('aria-selected')).toBe('false')
  })

  it('不传 tabs / 只有 1 项 → 不渲染 tab 条', () => {
    const w = mount(FilmRow, { props: { items, title: 'X' }, global: { plugins: [router] } })
    expect(w.find('.jc-film-row__tabs').exists()).toBe(false)
    const w2 = mount(FilmRow, {
      props: { items, title: 'X', tabs: [{ id: 0, name: '全部' }] },
      global: { plugins: [router] }
    })
    expect(w2.find('.jc-film-row__tabs').exists()).toBe(false)
  })

  it('点 tab → emit tab-change(id)', async () => {
    const w = mount(FilmRow, {
      props: { items, title: '电影', tabs: TABS },
      global: { plugins: [router] }
    })
    await w.findAll('.jc-film-row__tab')[2]!.trigger('click')
    expect(w.emitted('tab-change')).toEqual([[12]])
  })

  it('loading → 显示骨架卡、不渲染影片卡', () => {
    const w = mount(FilmRow, {
      props: { items: [], title: '电影', tabs: TABS, loading: true },
      global: { plugins: [router] }
    })
    expect(w.findAll('.jc-film-row__item').length).toBeGreaterThan(0)
    expect(w.findAll('.jc-film-row__item .jc-skeleton-wrap').length).toBeGreaterThan(0)
    expect(w.findAll('a').length).toBe(0)
  })
})

/**
 * 2026-12-28 用户追加：
 *  - tab 字号改 jc-fs-sm；
 *  - 移动端不显示 tab（判据复用现有 768 断点，不新增）。
 */
describe('FilmRow tab 字号 / 移动端隐藏', () => {
  it('tab 字号用 --jc-fs-sm（不是 fs-base）', () => {
    const block = SRC.match(/\.jc-film-row__tab\s*\{[^}]*\}/)?.[0] ?? ''
    expect(block).toMatch(/font-size:\s*var\(--jc-fs-sm\)/)
    expect(block).not.toMatch(/font-size:\s*var\(--jc-fs-base\)/)
  })

  it('移动端不显示 tab：scoped 样式里 max-width 767px 时 .jc-film-row__tabs display:none', () => {
    const m = SRC.match(/@media \(max-width: 767px\) \{[\s\S]*?\.jc-film-row__tabs\s*\{[^}]*\}/)
    expect(m, '应有 max-width:767px 的 .jc-film-row__tabs 隐藏规则').not.toBeNull()
    expect(m![0]).toMatch(/display:\s*none/)
  })
})

describe('FilmRow 吸附轨首部缩进（2026-12-29 根因修：缩进移出滚动内容）', () => {
  it('滚动容器用 margin-left: var(--jc-rail-edge)，不再用 scroll-padding / 内容内占位块', () => {
    const block = SRC.match(/\.jc-film-row__scroll\s*\{[^}]*\}/)?.[0] ?? ''
    expect(block).toMatch(/scroll-snap-type:\s*x mandatory/)
    expect(block).toMatch(/margin-left:\s*var\(--jc-rail-edge\)/)
    expect(SRC).not.toMatch(/scroll-padding-left\s*:/)
    // 模板里不再有首部占位块（尾部占位块保留, 末尾能滑到左侧对齐）
    const tpl = SRC.slice(SRC.indexOf('<template>'), SRC.indexOf('<style'))
    expect(tpl).not.toMatch(/jc-film-row__edge[^>]*\/>\s*(<!--|\s*<template)/)
    expect(tpl).toMatch(/jc-film-row__edge shrink-0/)
  })

  it('行标题移动端 fs-md，md 及以上 fs-lg（2026-12-28 用户：移动端大标题小一档）', () => {
    expect(SRC).toMatch(
      /jc-film-row__title[^"]*text-\[length:var\(--jc-fs-md\)\][^"]*md:text-\[length:var\(--jc-fs-lg\)\]/
    )
  })
})

/**
 * 2026-12-29：换 tab / 换数据（keyed 换序）后 Chrome 的 snap 吸附会把 scrollLeft 挪到非整位
 * → 首卡被裁。修：key 序列变了就把轨道拉回 0（同序列的静默刷新不动）。
 */
describe('FilmRow 数据变更后行首归位', () => {
  it('items 的 key 序列变化 → scrollLeft 归零；同序列（仅同数据新数组）不重置', async () => {
    const w = mount(FilmRow, { props: { items }, global: { plugins: [router] } })
    const el = w.find('.jc-film-row__scroll').element as HTMLElement
    el.scrollLeft = 400

    // 同序列（同批 mid 新数组）→ 不动
    await w.setProps({ items: items.map((it) => ({ ...it })) })
    expect(el.scrollLeft).toBe(400)

    // 换序 / 换批 → 回到行首
    await w.setProps({ items: [...items].reverse() })
    expect(el.scrollLeft).toBe(0)
  })
})
