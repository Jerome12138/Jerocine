import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { publicRoutes } from './routes.public'
import { manageRoutes } from './routes.manage'
import { registerGuards } from './guards'
import { scrollBehavior } from './scrollBehavior'
import { handleChunkLoadError, isChunkLoadError } from '@/utils/chunkReload'

/** 扩展 RouteMeta 类型 */
declare module 'vue-router' {
  interface RouteMeta {
    /** 布局壳 */
    layout?: 'public' | 'manage' | 'auth' | 'minimal'
    /** 是否需要登录 */
    requiresAuth?: boolean
    /** 是否需要管理员（role=1），自动隐含 requiresAuth */
    requiresAdmin?: boolean
    /** 浏览器标题 */
    title?: string
    /** keepAlive 缓存 */
    keepAlive?: boolean
  }
}

const routes: RouteRecordRaw[] = [
  ...publicRoutes,
  ...manageRoutes,
  {
    path: '/:pathMatch(.*)*',
    name: 'not-found',
    component: () => import('@/views/error/NotFoundView.vue'),
    meta: { layout: 'minimal', title: '页面不存在' }
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior
})

registerGuards(router)

// Telemetry: 路由变化记 PV (含 query 串)
router.afterEach((to) => {  void import('@/utils/telemetry').then(({ telemetry }) =>
    telemetry.trackPv(to.fullPath)
  )
})

/**
 * 动态 import 失败自动 reload — 新 deploy 把 dist/assets/XXX-[hash].js 文件全部换名,
 * 但 WebView 缓存里 index.html 还指向旧 hash. 用户跳路由 → 懒加载 component 取旧 chunk
 * → 404 → 触发 "'text/html' is not a valid JavaScript MIME type" 的 unhandled-rejection.
 * 一旦命中就 location.reload() 拿新 index.html + 新 chunk URLs, 错误自愈.
 *
 * ⚠ 接入 Service Worker 后必须加"一次性闸门"(见 @/utils/chunkReload):
 *   SW 接管后 reload 会命中 precache 的旧 index.html ⇒ 再次 404 ⇒ 再次 reload 成环.
 */
router.onError((err) => {
  if (!isChunkLoadError(err)) return
  if (typeof window === 'undefined') return
  handleChunkLoadError(err, {
    guardStore: window.sessionStorage,
    reload: () => window.location.reload(),
    getRegistration: () =>
      navigator.serviceWorker?.getRegistration?.() as
        | Promise<{ update: () => Promise<unknown> } | undefined>
        | undefined,
    track: (e, category, extra) => {
      void import('@/utils/telemetry').then(({ telemetry }) =>
        telemetry.trackError(e, category, extra)
      )
    },
    setTimer: (fn, ms) => window.setTimeout(fn, ms)
  })
})

export default router
