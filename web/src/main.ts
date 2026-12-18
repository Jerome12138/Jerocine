import { createApp } from 'vue'
import { createPinia } from 'pinia'

import 'virtual:uno.css'
import '@/assets/styles/reset.css'
import '@/assets/styles/theme.css'
// 老内核兼容层(Chrome<88 flex-gap/aspect-ratio 回退)必须最后加载
import '@/assets/styles/compat.css'

import App from './App.vue'
import router from './router'
import { installViewMode } from '@/composables/useViewMode'
import { initTheme } from '@/composables/useTheme'
import { telemetry } from '@/utils/telemetry'

// Mock 适配器已移除: 重构后对接真实 /api/v1 后端, 不再需要前端 mock。


const app = createApp(App)
const pinia = createPinia()

app.use(pinia)
app.use(router)

// Vue 组件级错误捕获 — 比 window.onerror 拿得到组件名 + props + lifecycle 信息,
// 是 "Script error. @ :0:0" 的替代信号源 (那个被 WebView 抹掉 source).
app.config.errorHandler = (err, instance, info) => {
  const compName = (instance as { $options?: { __name?: string; name?: string } } | null)
    ?.$options?.__name ??
    (instance as { $options?: { __name?: string; name?: string } } | null)?.$options?.name ??
    'unknown'
  telemetry.trackError(err as Error, 'vue-error', {
    component: compName,
    info, // lifecycle hook / event handler name
    path: window.location.pathname
  })
  console.error('[vue-errorHandler]', info, compName, err)
}

// 全局安装一次 viewMode（resize / storage 监听绑定到 window 生命周期）
installViewMode()
// 主题(亮/暗)：与 index.html 预涂对齐；首屏无错色帧
initTheme()

// 等路由初始导航完成(懒加载 chunk + 异步守卫)后再挂载。
// 否则首帧 useRoute() 返回 START_LOCATION('/') → layout 误判为 public,
// 刷新管理后台(/manage/*)时会先渲染首页导航与底部 tabbar, 路由就绪后才切回后台布局。
router
  .isReady()
  .then(() => {
    app.mount('#app')
  })
  .catch((err) => {
    console.error('[router-ready] 初始导航失败, 仍挂载:', err)
    app.mount('#app')
  })
