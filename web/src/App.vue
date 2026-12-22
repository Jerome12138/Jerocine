<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useViewMode } from '@/composables/useViewMode'
import { useSiteStore, useNavStore } from '@/stores'
import { buildPlayLink } from '@/stores/history'
import { telemetry } from '@/utils/telemetry'
import { startOnlineHeartbeat, trackPageview } from '@/utils/onlineHeartbeat'
import { startCloudSettingsSync } from '@/composables/useCloudSettings'
import { confirm } from '@/composables/useConfirm'
import { managePageRefreshSeq } from '@/composables/usePageRefresh'
import { syncThemeSurface } from '@/composables/useTheme'

// 布局壳静态导入（首屏必须）
import PublicLayout from '@/components/layout/PublicLayout.vue'
import ManageLayout from '@/components/layout/ManageLayout.vue'
import AuthLayout from '@/components/layout/AuthLayout.vue'
import MinimalLayout from '@/components/layout/MinimalLayout.vue'

const route = useRoute()
const router = useRouter()

// 主题 surface 跟随路由 layout（亮色只在管理后台生效；前台/认证/错误页强制暗色）
watch(
  () => route.meta.layout,
  (layout) => syncThemeSurface(typeof layout === 'string' ? layout : undefined),
  { immediate: true }
)

// 启动 view-mode 检测，写入 <html data-mode>
useViewMode()

const layoutMap = {
  public: PublicLayout,
  manage: ManageLayout,
  auth: AuthLayout,
  minimal: MinimalLayout
} as const

type LayoutKey = keyof typeof layoutMap

const currentLayout = computed(() => {
  const key = (route.meta.layout as LayoutKey | undefined) ?? 'public'
  return layoutMap[key] ?? PublicLayout
})

// Toast 容器懒加载（拦截器需要）
const ToastContainer = defineAsyncComponent(
  () => import('@/components/base/BaseToastContainer.vue')
)

// 顶部全局 API 进度条 (uiStore.loading 驱动)
const ApiProgressBar = defineAsyncComponent(
  () => import('@/components/base/ApiProgressBar.vue')
)

// 全局确认弹窗（替换原生 confirm，TV 友好）
const ConfirmDialog = defineAsyncComponent(
  () => import('@/components/base/BaseConfirmDialog.vue')
)

// 管理弹窗宿主（openManageDialog 函数化弹窗的渲染端, manage 区约定使用方）
const ManageDialogHost = defineAsyncComponent(
  () => import('@/components/manage/ManageDialogHost.vue')
)

// 路由切换中央 iOS spinner (覆盖所有 layout)
const RouteSpinner = defineAsyncComponent(
  () => import('@/components/layout/RouteSpinner.vue')
)

const siteStore = useSiteStore()
const navStore = useNavStore()


// 后台 logo 字段 → 浏览器标签页 icon（无 logo 时回退默认 favicon.svg）
function applyFavicon(url?: string | null): void {
  const href = url?.trim() || '/favicon.svg'
  let link = document.head.querySelector<HTMLLinkElement>('link[rel="icon"]')
  if (!link) {
    link = document.createElement('link')
    link.rel = 'icon'
    document.head.appendChild(link)
  }
  link.href = href
}

onMounted(() => {

  // Web 设置账号记忆: 登录态下拉取云端快照合并本地, 设置变更防抖上报(未登录纯本地)
  startCloudSettingsSync()

  // 全站在线心跳(匿名): 打开页面即在线; 播放状态由 PlayView(ArtPlayer) 驱动 watching。
  // PV: 首次载入由 startOnlineHeartbeat 的首跳计, 之后每次路由切换各计一次(不去重)。
  startOnlineHeartbeat()
  router.afterEach((to) => {
    trackPageview()
  })
  // 首页数据刷新钩子：原生壳回首页时调用（只重拉数据，不 reload 页面）
  // 用自定义事件解耦：首页各区块自行 listen('jc:home-data-refresh') 触发各自的 load()
  ;(window as unknown as { __jcHomeRefreshPending?: boolean }).__jcHomeRefreshPending = false
  ;(window as unknown as { __jcHomeDataRefresh?: () => void }).__jcHomeDataRefresh = () => {
    ;(window as unknown as { __jcHomeRefreshPending?: boolean }).__jcHomeRefreshPending = true
    window.dispatchEvent(new CustomEvent('jc:home-data-refresh'))
  }
  // 供首页在挂载时补消费（解决"事件早于监听注册"的竞态）
  ;(window as unknown as { __jcConsumeHomeRefresh?: () => boolean }).__jcConsumeHomeRefresh = () => {
    const w = window as unknown as { __jcHomeRefreshPending?: boolean }
    const pending = !!w.__jcHomeRefreshPending
    w.__jcHomeRefreshPending = false
    return pending
  }

  // 站点信息 / 顶级导航预热（并行，失败静默，不阻塞页面渲染）
  Promise.all([siteStore.ensureLoaded(), navStore.ensureLoaded()])
    .then(() => {
      applyFavicon(siteStore.basic?.logo)
    })
    .catch(() => {
      // 拦截器已统一 toast，这里仅吞错避免冒泡
    })

  // 开机一次性 diag snapshot — 设备/视口/UA/mode 全量上报, 后台一眼看到实际渲染态
  telemetry.reportDiag({ source: 'app-mount' })

  // 全局 JS 错误 → telemetry 上报
  if (typeof window !== 'undefined') {
    // 关键: 单纯 console.error() 调用不会触发 window.error → 不进 telemetry.
    // 这里 hook console.error, 拷一份到 telemetry 后再调原始 console.error 保留控制台输出.
    const origConsoleError = console.error.bind(console)
    console.error = (...args: unknown[]): void => {
      try {
        // 找到第一个 Error 参数; 没有就拼字符串
        const errArg = args.find((a) => a instanceof Error)
        if (errArg) {
          telemetry.trackError(errArg as Error, 'console-error', {
            args: args.map((a) => (a instanceof Error ? a.message : String(a))).join(' | ').slice(0, 500)
          })
        } else {
          const msg = args.map((a) => {
            if (typeof a === 'string') return a
            try { return JSON.stringify(a) } catch { return String(a) }
          }).join(' ').slice(0, 1000)
          telemetry.trackError(msg, 'console-error')
        }
      } catch {
        // 上报失败不能让 console.error 本身失效
      }
      origConsoleError(...args)
    }

    window.addEventListener('error', (ev) => {
      // Firefox iOS Reader Mode 注入的 __firefox__ polyfill 在非 Firefox 浏览器上访问
      // window.__firefox__.reader.checkReadability 会 throw. 这是浏览器/AdBlock 注入的
      // 第三方代码, 不在我们控制内, 直接吞掉避免污染列表.
      if (ev.message && /__firefox__|__webkit__messageHandlers|firefox_reader/i.test(ev.message)) {
        return
      }
      // WebView native evaluateJavascript 注入的事件回调若抛错, 浏览器吃掉 source
      // 信息 → message 退化成 "Script error.", filename/lineno 全 0. 不 toast (无诊断
      // 价值), 但仍上报为 'js-error-opaque' 类别让你在后台知道发生过 — 真实 stack
      // 改靠 app.config.errorHandler (Vue 组件错误) 上报.
      const isOpaque =
        ev.message === 'Script error.' && !ev.filename && !ev.lineno
      if (isOpaque) {
        telemetry.trackError('Script error (opaque)', 'js-error-opaque', {
          ua: navigator.userAgent,
          path: window.location.pathname
        })
        return
      }
      const msg = `${ev.message} @ ${ev.filename}:${ev.lineno}:${ev.colno}`
      telemetry.trackError(ev.error ?? msg, 'js-error', {
        file: ev.filename,
        line: ev.lineno,
        col: ev.colno
      })
      console.error('[jc-onerror]', msg, ev.error)
    })
    window.addEventListener('unhandledrejection', (ev) => {
      const msg = ev.reason instanceof Error ? `${ev.reason.message}\n${ev.reason.stack ?? ''}` : String(ev.reason)
      telemetry.trackError(ev.reason, 'unhandled-rejection')
      console.error('[jc-unhandled]', ev.reason)
    })
  }
})
</script>

<template>
  <component :is="currentLayout">
    <RouterView v-slot="{ Component, route: r }">
      <!--
        manage 后台: 不走 page transition. 500ms out-in 让菜单切换体感"加载不出来"
        (旧内容 500ms 淡出 → 中间空窗 → 新内容 500ms 淡入, 共 1s 以上无反馈).
        7aeb667 只去了 KeepAlive 不够, 这里再 bypass Transition 给工具型页面瞬时反馈.
        loading 状态交由各 view 自己的 Skeleton 兜底.
      -->
      <component
        v-if="r.meta.layout === 'manage'"
        :is="Component"
        :key="`${r.fullPath}#${managePageRefreshSeq}`"
      />
      <!--
        public 端: 去掉 mode="out-in" 与 leave 过渡. out-in 会让旧页先跑满 500ms
        淡出再 mount 新页, 中间一帧空窗, 体感"加载不出来" (旧页淡出→空窗→新页淡入 共 ~1s).
        现在旧页瞬时移除, 新页 150ms 淡入: 保留轻微动效但无空窗.
        (manage 后台见上方 v-if 分支, 完全无过渡.)
      -->
      <Transition v-else name="page">
        <!--
          key 用 path + 影片 id(不含 source/episode 等其它 query):
          切集/切源只改 source/episode, path 与 id 不变 → key 不变 → 播放页
          不 remount, 纯响应式动态更新播放信息(切集不再整页重建播放器)。
          仅换影片(id 变)或跨路由(path 变)才重建播放器, 避免跨影片状态污染。
        -->
        <component :is="Component" :key="r.path + (r.query.id ?? '')" />
      </Transition>
    </RouterView>
  </component>
  <ToastContainer />
  <ConfirmDialog />
  <ManageDialogHost />
  <ApiProgressBar />
  <RouteSpinner />
</template>

<style>
/*
 * public 页切换: 仅新页淡入 (150ms = --jc-dur-fast), 不定义 leave-* → 旧页瞬时移除, 无空窗.
 * 配合模板里去掉 mode="out-in", 消除原先 500ms 淡出 + 空窗 + 500ms 淡入的 ~1s 惩罚.
 * (实测主因之一: 用户感到"切页加载不出来" 多来自这段固定动画, 与网络无关.)
 */
.page-enter-active {
  transition: opacity var(--jc-dur-fast) var(--jc-ease-out);
}
.page-enter-from {
  opacity: 0;
}
</style>
