import { describe, it, expect, beforeEach } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'

/**
 * PublicHeader 结构守护（2026-12-14 重写）。
 *
 * 本文件原来锁的是「顶栏最右的刷新 / 设置按钮」（TV 模式专属入口）。
 * Web 端 TV 模式删除后，那组按钮（`TvHeaderActions` / `.jc-tv-actions`）一并移除，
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

  it('不再有 TV 模式的顶栏操作区（Web 端 TV 模式已删除）', async () => {
    const wrapper = await mountHeader(router)
    expect(wrapper.find('.jc-tv-actions').exists()).toBe(false)
  })
})