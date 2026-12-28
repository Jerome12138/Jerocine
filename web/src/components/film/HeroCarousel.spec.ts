import { describe, it, expect, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, resolve } from 'node:path'
import HeroCarousel from './HeroCarousel.vue'
import type { HeroItem } from '@/types/film'

/**
 * HeroCarousel 缩略图指示条（2026-12-28 用户：按截图改）
 *
 * 口径：
 *  - 只针对 ≥1024（原来有竖海报缩略图的那档）改：右下角放一组缩略图，当前张放大高亮 + 底部
 *    进度条（指示标并进来），末尾的 > 是下一张；原左右切换按钮 + 底部指示条在 ≥1024 隐藏；
 *  - <1024 维持原样（左右箭头 + 底部指示条）—— 缩略图条默认 display:none，只在 ≥1024 显示；
 *  - 原右侧大竖海报（.jc-hero__poster）被缩略图条取代（不然右下角会撞）。
 */

const router = createRouter({
  history: createMemoryHistory(),
  routes: [{ path: '/:pathMatch(.*)*', component: { template: '<div />' } }]
})

const ITEMS: HeroItem[] = [
  { mid: 101, name: '请原地结婚', cover: 'https://x/c1.jpg', poster: 'https://x/p1.jpg' },
  { mid: 102, name: '九职业超变版', cover: 'https://x/c2.jpg', poster: 'https://x/p2.jpg' },
  { mid: 103, name: '仙逆', cover: 'https://x/c3.jpg', poster: 'https://x/p3.jpg' }
]

function mountHero(props: Record<string, unknown> = {}) {
  return mount(HeroCarousel, {
    props: { items: ITEMS, ...props },
    global: { plugins: [router] }
  })
}

const here = dirname(fileURLToPath(import.meta.url))
const src = readFileSync(resolve(here, 'HeroCarousel.vue'), 'utf8')

describe('HeroCarousel 缩略图指示条（≥1024 专用）', () => {
  it('每个 slide 一张缩略图 + 片名；缩略图用竖图 cover（缺则回退横图 poster）', () => {
    const w = mountHero()
    const thumbs = w.findAll('.jc-hero__thumb')
    expect(thumbs).toHaveLength(3)
    expect(thumbs.map((t) => t.find('.jc-hero__thumb-title').text())).toEqual([
      '请原地结婚',
      '九职业超变版',
      '仙逆'
    ])
    expect(thumbs[0]!.find('.jc-hero__thumb-poster').attributes('style')).toContain('c1.jpg')

    const w2 = mountHero({ items: [{ mid: 1, name: '无竖图', poster: 'https://x/p1.jpg' }] })
    // 只有 1 张 slide → 缩略图条/指示都不渲染（total > 1 才显示）
    expect(w2.find('.jc-hero__thumbs').exists()).toBe(false)
    const w3 = mountHero({
      items: [
        { mid: 1, name: 'A', poster: 'https://x/p1.jpg' },
        { mid: 2, name: 'B', poster: 'https://x/p2.jpg' }
      ]
    })
    expect(w3.find('.jc-hero__thumb-poster').attributes('style')).toContain('p1.jpg')
  })

  it('当前张高亮（--active）+ 只有当前张有进度条；点缩略图切到那一张', async () => {
    const w = mountHero()
    let thumbs = w.findAll('.jc-hero__thumb')
    expect(thumbs[0]!.classes()).toContain('jc-hero__thumb--active')
    expect(thumbs[1]!.classes()).not.toContain('jc-hero__thumb--active')
    expect(w.findAll('.jc-hero__thumb-progress')).toHaveLength(1)

    await thumbs[2]!.trigger('click')
    thumbs = w.findAll('.jc-hero__thumb')
    expect(thumbs[2]!.classes()).toContain('jc-hero__thumb--active')
    expect(w.find('.jc-hero__title').text()).toBe('仙逆')
  })

  it('>5 张时末尾才出「下一张 >」按钮（2026-12-28 用户）；≤5 张不加按钮', async () => {
    const w = mountHero()
    expect(w.find('.jc-hero__thumb-next').exists()).toBe(false)

    const many: HeroItem[] = Array.from({ length: 6 }, (_, i) => ({
      mid: 200 + i,
      name: `片${i + 1}`,
      cover: `https://x/c${i + 1}.jpg`
    }))
    const w6 = mountHero({ items: many })
    const next = w6.find('.jc-hero__thumb-next')
    expect(next.exists()).toBe(true)
    await next.trigger('click')
    expect(w6.find('.jc-hero__title').text()).toBe('片2')
  })

  it('原右侧大竖海报已移除（缩略图条取代它）', () => {
    const w = mountHero()
    expect(w.find('.jc-hero__poster').exists()).toBe(false)
    expect(src).not.toContain('jc-hero__poster {')
  })

  it('CSS 锁：缩略图条默认隐藏、≥1024 显示；≥1024 隐藏左右箭头与底部指示条', () => {
    const thumbs = src.match(/\.jc-hero__thumbs\s*\{[^}]*\}/)?.[0] ?? ''
    expect(thumbs).toMatch(/display:\s*none/)
    const block = src.match(/@media \(min-width: 1024px\) \{\s*\.jc-hero__thumbs \{[^}]*\}[\s\S]*?\}/)?.[0] ?? ''
    expect(block).toMatch(/\.jc-hero__thumbs\s*\{[^}]*display:\s*flex/)
    expect(block).toMatch(/\.jc-hero__arrow,\s*\.jc-hero__bars\s*\{[^}]*display:\s*none/)
  })

  it('CSS 锁：缩略图宽 100px（2026-12-28 用户：太小，加到 100）', () => {
    const poster = src.match(/\n\.jc-hero__thumb-poster\s*\{[^}]*\}/)?.[0] ?? ''
    expect(poster).toMatch(/width:\s*100px/)
    expect(poster).toMatch(/aspect-ratio:\s*3 \/ 4/)
  })

  it('CSS 锁：片名宽度不超卡片宽（按钮定宽 100px）+ 超出省略', () => {
    const thumb = src.match(/\n\.jc-hero__thumb\s*\{[^}]*\}/)?.[0] ?? ''
    expect(thumb).toMatch(/width:\s*100px/)
    const title = src.match(/\n\.jc-hero__thumb-title\s*\{[^}]*\}/)?.[0] ?? ''
    expect(title).toMatch(/max-width:\s*100%/)
    expect(title).toMatch(/overflow:\s*hidden/)
    expect(title).toMatch(/text-overflow:\s*ellipsis/)
    expect(title).toMatch(/white-space:\s*nowrap/)
  })

  it('CSS 锁：轮播高度在 ≥2048 / ≥2200 两档分别加高 50px', () => {
    const at = (min: number) =>
      src.match(new RegExp(`@media \\(min-width: ${min}px\\) \\{\\s*\\.jc-hero \\{[^}]*\\}`))?.[0] ?? ''
    expect(at(2048)).toMatch(/\+\s*50px/)
    expect(at(2200)).toMatch(/\+\s*100px/)
  })

  it('缩略图条贴在轮播区域内右下角（absolute + bottom/right，不是背景层）', () => {
    const w = mountHero()
    const strip = w.find('.jc-hero__thumbs')
    expect(strip.classes()).toContain('absolute')
    expect(strip.classes().join(' ')).toContain('bottom-')
    expect(strip.classes().join(' ')).toContain('right-')
    // 必须在 section(.jc-hero) 内，与背景层(.jc-hero__layers)同级
    expect(strip.element.parentElement?.classList.contains('jc-hero')).toBe(true)
  })
})
