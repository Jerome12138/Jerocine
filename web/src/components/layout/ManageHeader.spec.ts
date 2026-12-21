import { describe, it, expect, beforeEach, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import ManageHeader from './ManageHeader.vue'
import { useUserStore } from '@/stores/user'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, resolve } from 'node:path'

const here = dirname(fileURLToPath(import.meta.url))

const router = createRouter({
  history: createMemoryHistory(),
  routes: [
    { path: '/', component: { template: '<div />' }, meta: { title: 'Home' } },
    { path: '/manage/index', component: { template: '<div />' }, meta: { title: 'Dashboard' } },
    { path: '/login', component: { template: '<div />' } },
    { path: '/:pathMatch(.*)*', component: { template: '<div />' } }
  ]
})

async function mountHeader(props: Record<string, unknown> = {}) {
  await router.push('/manage/index')
  await router.isReady()
  return mount(ManageHeader, {
    props,
    global: { plugins: [router] }
  })
}

describe('ManageHeader 汉堡按钮分支', () => {
  beforeEach(() => setActivePinia(createPinia()))

  // 汉堡按钮 = 模板里第一个 button (在 header 左侧 div 里)
  function hamburger(w: ReturnType<typeof mount>) {
    return w.findAll('button')[0]
  }

  it('showHamburger=true → 汉堡按钮 click 时 emit toggle-drawer', async () => {
    const w = await mountHeader({ showHamburger: true })

    await hamburger(w).trigger('click')

    expect(w.emitted('toggle-drawer')).toBeTruthy()
  })

  it('showHamburger=false (desktop) → 不渲染汉堡按钮(侧栏折叠已移除, 无开关)', async () => {
    const w = await mountHeader({})
    // 模板中不存在带 sr-only 的汉堡按钮
    const hasHamburger = w.findAll('button').some((b) => b.find('.sr-only').exists())
    expect(hasHamburger).toBe(false)
  })

  it('showHamburger=true → sr-only 文案为「打开菜单」', async () => {
    const w = await mountHeader({ showHamburger: true })
    expect(hamburger(w).find('.sr-only').text()).toBe('打开菜单')
  })

  it('汉堡按钮视觉尺寸绑 --jc-ctrl-h（命中面积靠 .jc-hotarea 热区补, 不再写死 44px）', async () => {
    const w = await mountHeader({ showHamburger: true })
    const cls = hamburger(w).classes()
    expect(cls).toContain('!min-h-[var(--jc-ctrl-h)]')
    expect(cls).toContain('!min-w-[var(--jc-ctrl-h)]')
    expect(cls).toContain('jc-hotarea')
  })

  it('顶栏显示当前页面标题(设计稿 .mheader__t, 与 route.meta.title 同源) —— 页面唯一 h1', async () => {
    const w = await mountHeader({})
    // 页面标题由顶栏唯一承载（ManagePageHeader 已去重、不再渲染 h1）
    const h1 = w.find('h1.jc-mheader__title')
    expect(h1.exists()).toBe(true)
    expect(h1.text()).toBe('Dashboard')
    expect(w.findAll('h1')).toHaveLength(1)
    expect(w.find('h2').exists()).toBe(false)
  })

  it('面包屑：标题左侧带分类名（与侧栏菜单同一份数据）+ 分隔符', async () => {
    const w = await mountHeader({})
    // /manage/index 属「概览」组
    expect(w.find('.jc-mheader__group').text()).toBe('概览')
    expect(w.find('.jc-mheader__sep').text()).toBe('/')
    expect(w.find('h1.jc-mheader__title').text()).toBe('Dashboard')
  })

  it('面包屑：未挂菜单的路由只显示页面名（无分类名/分隔符）', async () => {
    const w = await mountHeader({})
    await router.push('/manage/some-unknown-page')
    await router.isReady()
    expect(w.find('.jc-mheader__group').exists()).toBe(false)
    expect(w.find('.jc-mheader__sep').exists()).toBe(false)
    expect(w.find('h1.jc-mheader__title').exists()).toBe(true)
  })

  it('头像左侧有「刷新当前页」按钮：点击使 managePageRefreshSeq +1（当前路由视图重挂载）', async () => {
    const w = await mountHeader({})
    const btn = w.find('button[aria-label="刷新当前页"]')
    expect(btn.exists()).toBe(true)
    expect(btn.attributes('title')).toBe('刷新当前页')
    // 落在头像按钮之前（DOM 顺序：刷新按钮 → 账号按钮）
    const html = w.html()
    expect(html.indexOf('刷新当前页')).toBeLessThan(html.indexOf('账号菜单'))
    const { managePageRefreshSeq } = await import('@/composables/usePageRefresh')
    const before = managePageRefreshSeq.value
    await btn.trigger('click')
    expect(managePageRefreshSeq.value).toBe(before + 1)
  })

  it('顶栏底边有可见分割线（--jc-border-default 发丝线，滚动时也看得见）', async () => {
    const w = await mountHeader({})
    const cls = w.find('header').classes()
    // 不再用工具类 border-subtle(0.06 几乎看不见)，改 scoped CSS 的 border-bottom: 1px solid var(--jc-border-default)
    expect(cls).not.toContain('border-b')
    expect(w.find('header').attributes('style') ?? '').toBeDefined()
    const src = readFileSync(resolve(here, 'ManageHeader.vue'), 'utf8')
    expect(src).toContain('border-bottom: 1px solid var(--jc-border-default)')
  })

  it('汉堡按钮图标与侧栏同套线性图标(line-menu)', async () => {
    const w = await mountHeader({ showHamburger: true })
    expect(hamburger(w).find('svg').attributes('stroke')).toBe('currentColor')
  })

  it('未登录时 displayName 取 store 兜底「用户」, 不再显示「管理员」', async () => {
    const w = await mountHeader({})
    const userStore = useUserStore()
    // userStore.info 默认未设置 → displayName 兜底 '用户'
    expect(userStore.displayName).toBe('用户')
    const userBtn = w.find('.jc-mheader__user')
    expect(userBtn.attributes('title')).toBe('用户')
    expect(userBtn.attributes('title')).not.toContain('管理员')
  })

  it('已登录且 nickName 存在 → 昵称上 title、无头像图时用首字渐变圆钮', async () => {
    const userStore = useUserStore()
    userStore.info = { id: 1, nickName: '老王', avatar: 'empty' }
    const w = await mountHeader({})
    expect(w.find('.jc-mheader__user').attributes('title')).toBe('老王')
    const avatar = w.find('.jc-mheader__avatar')
    expect(avatar.element.tagName).toBe('SPAN')
    expect(avatar.text()).toBe('老')
  })

  it('有真实头像图 → 渲染 img 圆头像(30px), 不再用首字母圆钮', async () => {
    const userStore = useUserStore()
    userStore.info = { id: 1, nickName: '老王', avatar: 'https://example.com/a.png' }
    const w = await mountHeader({})
    const avatar = w.find('.jc-mheader__avatar')
    expect(avatar.element.tagName).toBe('IMG')
    expect(avatar.attributes('src')).toBe('https://example.com/a.png')
    expect(avatar.classes()).toContain('jc-mheader__avatar--img')
  })

  // ---- 壳层布局回归锁(C 线 §1): flex-between 是无定义死类, header 曾竖排溢出 ----
  it('header 为横向 flex 行且左右分布(items-center + justify-between), 死类 flex-between 不回归', async () => {
    const w = await mountHeader({})
    const cls = w.find('header').classes()
    expect(cls).toContain('flex')
    expect(cls).toContain('items-center')
    expect(cls).toContain('justify-between')
    expect(cls).not.toContain('flex-between')
  })
})
