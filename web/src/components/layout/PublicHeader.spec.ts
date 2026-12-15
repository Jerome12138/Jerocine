import { describe, it, expect, beforeEach } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'

/**
 * PublicHeader 结构守护（2026-12-14 重写）。
 *
 * 本文件锁的是顶栏结构：只保留站名 / 搜索 / 导航 / 移动端菜单。
 * 原三条断言已无对象；这里换成两条仍有价值的结构事实。
 */

import PublicHeader from './PublicHeader.vue'

function makeRouter(): Router {
  const stub = { template: '<div />' }
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', name: 'home', component: stub },
      { path: '/index', name: 'index', component: stub },
      { path: '/settings', name: 'settings', component: stub },
      { path: '/login', name: 'login', component: stub },
      { path: '/history', name: 'history', component: stub },
      { path: '/favorites', name: 'favorites', component: stub },
      { path: '/filmClassify', name: 'classify', component: stub },
      { path: '/:pathMatch(.*)*', component: stub },
    ],
  })
}

async function mountHeader(router: Router) {
  await router.push('/')
  await router.isReady()
  return mount(PublicHeader, { global: { plugins: [router] } })
}

describe('PublicHeader × 顶栏结构', () => {
  let router: Router

  beforeEach(() => {
    setActivePinia(createPinia())
    localStorage.clear()
    router = makeRouter()
  })

  it('渲染出顶栏容器与导航胶囊', async () => {
    const wrapper = await mountHeader(router)
    expect(wrapper.find('.jc-header__inner').exists()).toBe(true)
    expect(wrapper.find('.jc-header__nav').exists()).toBe(true)
  })

  it('顶栏没有额外的操作区按钮', async () => {
    const wrapper = await mountHeader(router)
    expect(wrapper.find('.jc-tv-actions').exists()).toBe(false)
  })
})