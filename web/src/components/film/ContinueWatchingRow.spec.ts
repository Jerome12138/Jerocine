import { describe, it, expect, beforeEach } from 'vitest'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, resolve } from 'node:path'
import { mount, RouterLinkStub } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import ContinueWatchingRow from './ContinueWatchingRow.vue'
import { useHistoryStore } from '@/stores'

/**
 * 首页「继续观看」横滚区单测:
 *  - 无历史 → 整块不渲染
 *  - 有历史 → 渲染标题 + 卡片(链到 record.link 续播)
 *  - 最多取 12 条
 *
 * 用本地模式(未登录)的 history store: store.record() 即写内存 + localStorage, list 立即可读。
 */
const mountOpts = {
  global: {
    stubs: { RouterLink: RouterLinkStub, BaseIcon: true, BaseImage: true }
  }
}

describe('ContinueWatchingRow', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    localStorage.clear()
    // cookie 也清（store 从 cookie + localStorage 合并读；localStorage.clear 清不到 cookie）
    document.cookie = 'filmHistory=; max-age=0; path=/'
  })

  it('无观看历史时整块不渲染', () => {
    const w = mount(ContinueWatchingRow, mountOpts)
    expect(w.find('.jc-continue').exists()).toBe(false)
  })

  it('有历史时渲染"继续观看"标题与卡片', () => {
    const store = useHistoryStore()
    store.record({
      id: '1',
      name: '片A',
      link: '/play?id=1&source=x&episode=0',
      episode: '第1集',
      currentTime: 300,
      duration: 1000
    })
    store.record({
      id: '2',
      name: '片B',
      link: '/play?id=2&source=x&episode=0',
      episode: '第2集'
    })
    const w = mount(ContinueWatchingRow, mountOpts)
    expect(w.find('.jc-continue').exists()).toBe(true)
    expect(w.text()).toContain('继续观看')
    expect(w.text()).toContain('片A')
    expect(w.text()).toContain('片B')
    expect(w.findAll('.jc-continue__item').length).toBe(2)
  })

  it('最多取 12 条', () => {
    const store = useHistoryStore()
    for (let i = 0; i < 20; i++) {
      store.record({
        id: String(i),
        name: '片' + i,
        link: `/play?id=${i}&source=x&episode=0`,
        episode: '第1集'
      })
    }
    const w = mount(ContinueWatchingRow, mountOpts)
    expect(w.findAll('.jc-continue__item').length).toBe(12)
  })

  it('有 duration 的记录：进度条画在海报内部底部（.jc-film-card__progress），宽度按 currentTime/duration', () => {
    const store = useHistoryStore()
    store.record({
      id: '1',
      name: '片A',
      link: '/play?id=1&source=x&episode=0',
      episode: '第1集',
      currentTime: 300,
      duration: 1000
    })
    const w = mount(ContinueWatchingRow, mountOpts)
    const bar = w.find('.jc-film-card__progress')
    expect(bar.exists()).toBe(true)
    expect(bar.find('span').attributes('style')).toContain('width: 30%')
    // 不再有「图下方」进度条
    expect(w.find('.jc-film-card__progress-below').exists()).toBe(false)
  })

  it('无 duration 的记录：不画进度条（没有可算的百分比，不造数）', () => {
    const store = useHistoryStore()
    store.record({
      id: '2',
      name: '片B',
      link: '/play?id=2&source=x&episode=0',
      episode: '第1集',
      currentTime: 300
    })
    const w = mount(ContinueWatchingRow, mountOpts)
    expect(w.find('.jc-film-card__progress').exists()).toBe(false)
  })

  it('卡片链接指向 record.link(续播 /play)', () => {
    const store = useHistoryStore()
    store.record({
      id: '1',
      name: '片A',
      link: '/play?id=1&source=x&episode=0',
      episode: '第1集'
    })
    const w = mount(ContinueWatchingRow, mountOpts)
    const links = w.findAllComponents(RouterLinkStub)
    const playLink = links.find((l) => String(l.props('to')).includes('/play?id=1'))
    expect(playLink).toBeTruthy()
  })
})

/**
 * 2026-12-28：
 *  - 修「有时候继续观看的影片太靠左导致被截断」：首部缩进移到滚动容器 margin-left（2026-12-29 根因修）；
 *  - 区块大标题移动端字号小一档。
 */
describe('ContinueWatchingRow 样式锁', () => {
  const src = readFileSync(resolve(dirname(fileURLToPath(import.meta.url)), 'ContinueWatchingRow.vue'), 'utf8')

  it('横向滚动容器靠 margin-left 给首部缩进、不再用 scroll-padding（否则 mandatory 吸附会把首卡顶到左沿/被裁）', () => {
    const block = src.match(/\.jc-continue__scroll\s*\{[^}]*\}/)?.[0] ?? ''
    expect(block).toMatch(/scroll-snap-type:\s*x mandatory/)
    expect(block).toMatch(/margin-left:\s*var\(--jc-rail-edge\)/)
    expect(src).not.toMatch(/scroll-padding-left\s*:/)
    // 首部缩进不能在滚动内容里（flex gap 会额外加在占位块与首卡之间, 吸附点就歪了）
    const tpl = src.slice(src.indexOf('<template>'), src.indexOf('<style'))
    expect(tpl).not.toMatch(/jc-continue__edge[^>]*\/>\s*<FilmCard/)
  })

  it('标题移动端用 fs-md，md 及以上回到 fs-lg', () => {
    expect(src).toMatch(/jc-continue__title[^"]*text-\[length:var\(--jc-fs-md\)\][^"]*md:text-\[length:var\(--jc-fs-lg\)\]/)
  })
})
