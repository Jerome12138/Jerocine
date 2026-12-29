import { describe, it, expect, beforeEach, afterEach } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import ManageSidebar from './ManageSidebar.vue'

const router = createRouter({
  history: createMemoryHistory(),
  routes: [{ path: '/:pathMatch(.*)*', component: { template: '<div />' } }]
})

function clearBody(): void {
  while (document.body.firstChild) document.body.removeChild(document.body.firstChild)
}

function mountSidebar(props: Record<string, unknown> = {}) {
  return mount(ManageSidebar, {
    props,
    global: { plugins: [router] },
    attachTo: document.body
  })
}

describe('ManageSidebar variant', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    clearBody()
  })
  afterEach(() => {
    clearBody()
  })

  it('variant=drawer + open=true → 渲染 drawer 全屏 root', () => {
    mountSidebar({ variant: 'drawer', open: true })
    expect(document.querySelector('.jc-drawer-root')).toBeTruthy()
    expect(document.querySelector('.jc-drawer-panel')).toBeTruthy()
    expect(document.querySelector('.jc-drawer-mask')).toBeTruthy()
  })

  it('variant=drawer + open=false → 不渲染 drawer', () => {
    mountSidebar({ variant: 'drawer', open: false })
    expect(document.querySelector('.jc-drawer-root')).toBeNull()
  })

  it('variant=mini → aside style width 72px, 且菜单项带可见中文标签(触屏无 hover 可辨识)', () => {
    mountSidebar({ variant: 'mini' })
    const aside = document.querySelector('aside') as HTMLElement
    expect(aside.style.width).toBe('72px')
    const labels = aside.querySelectorAll('.jc-mside__mini-label')
    expect(labels.length).toBeGreaterThanOrEqual(10)
    expect(Array.from(labels).some((el) => el.textContent === '影片列表')).toBe(true)
    expect(Array.from(labels).some((el) => el.textContent === '系统设置')).toBe(true)
    expect(Array.from(labels).some((el) => el.textContent === '在线会话')).toBe(true)
  })

  it('variant=full → aside style width 220px, 且历史折叠偏好不再生效(折叠已移除)', () => {
    localStorage.setItem('jc-sidebar-collapsed', '1')
    mountSidebar({ variant: 'full' })
    const aside = document.querySelector('aside') as HTMLElement
    expect(aside.style.width).toBe('220px')
  })

  it('drawer 模式 panel 宽度 260px', () => {
    mountSidebar({ variant: 'drawer', open: true })
    const panel = document.querySelector('.jc-drawer-panel') as HTMLElement
    expect(panel.classList.contains('w-[260px]')).toBe(true)
  })

  it('full 模式: 分组五段(概览/内容/采集与任务/用户/系统), 底部是「返回前台」', () => {
    mountSidebar({ variant: 'full' })
    const aside = document.querySelector('aside') as HTMLElement
    const groups = Array.from(aside.querySelectorAll('.jc-mside__grp')).map((el) => el.textContent)
    expect(groups).toEqual(['概览', '内容', '采集与任务', '用户', '系统'])
    const foot = aside.querySelector('.jc-mside__foot') as HTMLElement
    expect(foot.textContent).toContain('返回前台')
    // 原先挂在导航顶部的「返回影视首页」已按设计稿挪到底部
    expect(aside.querySelector('nav')?.textContent).not.toContain('返回影视首页')
    const hrefs = Array.from(aside.querySelectorAll('a')).map((a) => a.getAttribute('href'))
    // 2026-12-18 菜单调整：采集失败列表不再显示在菜单（路由仍可达）
    expect(hrefs).not.toContain('/manage/collect/failures')
    // 直播源挪到采集源正下方；域名替换、集名归一并入「采集与任务」
    const idx = (h: string) => hrefs.indexOf(h)
    expect(idx('/manage/live')).toBe(idx('/manage/collect') + 1)
    const grabIdx = hrefs.indexOf('/manage/collect')
    expect(idx('/manage/epid')).toBeGreaterThan(grabIdx)
    expect(idx('/manage/system/domain-replace')).toBeGreaterThan(grabIdx)
    // 内容组只剩 3 项：影片列表 / 分类管理 / 首页轮播
    const itemTexts = Array.from(aside.querySelectorAll('.jc-mside__group')).map((g) =>
      Array.from(g.querySelectorAll('.jc-mside__item')).map((it) => it.textContent?.trim())
    )
    expect(itemTexts[1]).toEqual(['影片列表', '分类管理', '首页轮播'])
    expect(itemTexts[2]).toEqual(['采集源', '直播源', '域名替换', '集名归一', '任务中心'])
    // 「用户」组单独列出 3 项；「系统」组只剩系统/文件/组件样式
    expect(itemTexts[3]).toEqual(['用户管理', '注册审核', '在线会话'])
    expect(itemTexts[4]).toEqual(['系统设置', 'APK 版本', '文件上传', '文件库', '组件样式'])
    expect(hrefs).not.toContain('/manage/collect/jobs')
  })

  it('full 模式: 顶部品牌只有渐变品牌字「站点名后台」，不带 logo 图标', () => {
    mountSidebar({ variant: 'full' })
    const aside = document.querySelector('aside') as HTMLElement
    expect(aside.querySelector('.jc-mside__brand')?.textContent).toContain('后台')
    expect(aside.querySelector('.jc-mside__mark')).toBeNull()
  })

  it('mini 模式: 品牌为站点名首字（无图标），title 给全名', () => {
    mountSidebar({ variant: 'mini' })
    const aside = document.querySelector('aside') as HTMLElement
    const logo = aside.querySelector('.jc-mside__logo') as HTMLElement
    expect(logo.getAttribute('title')).toBe('Jerocine后台')
    expect(aside.querySelector('.jc-mside__mark')).toBeNull()
    expect(aside.querySelector('.jc-mside__brand')?.textContent).toBe('J')
  })

  it('full 模式: 菜单区挂 jc-scrollauto + jc-scroll-y（滚动条滚动显形、停 700ms 渐隐）', () => {
    mountSidebar({ variant: 'full' })
    const nav = document.querySelector('aside nav') as HTMLElement
    expect(nav.classList.contains('jc-scrollauto')).toBe(true)
    expect(nav.classList.contains('jc-scroll-y')).toBe(true)
  })

  it('导航图标用设计稿同款线性集(line-*) —— stroke 渲染、非实心', () => {
    mountSidebar({ variant: 'full' })
    const nav = document.querySelector('aside nav') as HTMLElement
    const icons = Array.from(nav.querySelectorAll('.jc-mside__icon svg'))
    expect(icons.length).toBeGreaterThanOrEqual(18)
    expect(icons.every((svg) => svg.getAttribute('fill') === 'none')).toBe(true)
    expect(icons.every((svg) => svg.getAttribute('stroke') === 'currentColor')).toBe(true)
    // 每项 icon 都必须是 line- 前缀（未知名字会渲染空 path）
    const empty = icons.filter((svg) => !svg.querySelector('path')?.getAttribute('d'))
    expect(empty).toHaveLength(0)
  })

  it('drawer 模式点击遮罩 emit close', async () => {
    const w = mountSidebar({ variant: 'drawer', open: true })
    const mask = document.querySelector('.jc-drawer-mask') as HTMLElement
    mask.dispatchEvent(new Event('click', { bubbles: true }))
    await w.vm.$nextTick()
    expect(w.emitted('close')).toBeTruthy()
  })

  it('drawer 模式点击菜单 item emit close', async () => {
    const w = mountSidebar({ variant: 'drawer', open: true })
    const link = document.querySelector('.jc-drawer-root a') as HTMLElement
    link.dispatchEvent(new Event('click', { bubbles: true }))
    await w.vm.$nextTick()
    expect(w.emitted('close')).toBeTruthy()
  })

  it('full 模式点击菜单 item 不 emit close', async () => {
    const w = mountSidebar({ variant: 'full' })
    const link = document.querySelector('aside a') as HTMLElement
    link.dispatchEvent(new Event('click', { bubbles: true }))
    await w.vm.$nextTick()
    expect(w.emitted('close')).toBeUndefined()
  })
})
