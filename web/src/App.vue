<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useViewMode } from '@/composables/useViewMode'
import { useSiteStore, useNavStore, useHistoryStore } from '@/stores'
import { buildPlayLink } from '@/stores/history'
import { jerocine, isNative } from '@/utils/jerocineNative'
import { telemetry } from '@/utils/telemetry'
import { startOnlineHeartbeat, trackPageview, touchNativeWatching } from '@/utils/onlineHeartbeat'
import { startCloudSettingsSync } from '@/composables/useCloudSettings'
import { confirm } from '@/composables/useConfirm'

// 布局壳静态导入（首屏必须）
import PublicLayout from '@/components/layout/PublicLayout.vue'
import ManageLayout from '@/components/layout/ManageLayout.vue'
import AuthLayout from '@/components/layout/AuthLayout.vue'
import MinimalLayout from '@/components/layout/MinimalLayout.vue'

const route = useRoute()
const router = useRouter()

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
const historyStore = useHistoryStore()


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

  // 全站在线心跳(匿名): 打开页面即在线; 播放状态由 PlayView(ArtPlayer) 与
  // native playerProgress 事件分别驱动 watching。
  // PV: 首次载入由 startOnlineHeartbeat 的首跳计, 之后每次路由切换各计一次(不去重)。
  startOnlineHeartbeat()
  router.afterEach((to) => {
    trackPageview()
    // 路由变化上报原生：用于"二级页停留 ≥30s 后回首页只刷数据"（Android 壳）
    try {
      ;(window as unknown as { JerocineNative?: { markRoute?: (p: string) => void } })
        .JerocineNative?.markRoute?.(to.path)
    } catch {
      /* 纯 web 端没有该桥，忽略 */
    }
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

  // Bridge 双向健康检查 (仅 native): web 发 echoTest → native 200ms 后回 echoReply.
  // 收到 reply 即上报一条 telemetry — 后台同时有 snapshot (web→native) + echoReply
  // (native→web) 就证明两个方向都通.
  if (isNative()) {
    const nonce = 'echo_' + Date.now().toString(36) + Math.random().toString(36).slice(2, 6)
    const t = Date.now()
    const unsub = jerocine.on('echoReply', (payload) => {
      const p = payload as { nonce?: string; t?: number; replyAt?: number } | null
      const rtt = p?.t ? Date.now() - p.t : -1
      telemetry.track('action', {
        category: 'diag',
        action: 'bridge-echo',
        label: p?.nonce === nonce ? 'roundtrip-ok' : 'nonce-mismatch',
        value: rtt,
        extra: { nonce, replyNonce: p?.nonce, rtt }
      })
      unsub()
    })
    const ack = jerocine.call('echoTest', { nonce, t })
    if (!ack.ok) {
      telemetry.track('action', {
        category: 'diag',
        action: 'bridge-echo',
        label: 'invoke-failed',
        extra: { error: ack.error ?? '' }
      })
    }
    // 3s 内没收到 reply 也上报一条, 标记"单向通 / 反向断"
    window.setTimeout(() => {
      unsub() // 幂等
      // 如果已经上报过 roundtrip-ok, 这里再加一条 timeout 也无害 (用 dedupe 合并)
    }, 3000)
  }

  // 全局 JS 错误 → telemetry 上报 + native toast 调试
  if (typeof window !== 'undefined') {
    // 关键: native 的 WebChromeClient.onConsoleMessage 监听了 console.error 弹 Toast,
    // 但单纯 console.error() 调用不会触发 window.error → 不进 telemetry → "toast 看到了
    // 但后台查不到". 这里 hook console.error, 拷一份到 telemetry 后再调原始 console.error
    // 保留 native 显示行为.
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
      // 改靠 app.config.errorHandler (Vue 组件错误) + jerocineNative 内 try/catch 上报.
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
      if (isNative()) jerocine.toast('ERR: ' + msg, true)
      console.error('[jc-onerror]', msg, ev.error)
    })
    window.addEventListener('unhandledrejection', (ev) => {
      const msg = ev.reason instanceof Error ? `${ev.reason.message}\n${ev.reason.stack ?? ''}` : String(ev.reason)
      telemetry.trackError(ev.reason, 'unhandled-rejection')
      if (isNative()) jerocine.toast('REJECT: ' + msg.slice(0, 200), true)
      console.error('[jc-unhandled]', ev.reason)
    })
  }

  // Jerocine TV APK Native 事件订阅
  if (isNative()) {
    // 注: KEYCODE_MENU 现由 native (MainActivity) 直接弹原生设置侧边栏处理,
    // 不再透传 keyMenu 事件给 web. 此处保留 jerocine.on 仅用于播放器相关事件.

    // 原生播放器事件 → 写历史. 3 类:
    //   playerProgress (5s tick): 同步 episodeIndex + position, 不带 duration
    //   playerEpisodeChange (切集瞬间): 立即把 episodeIndex 推过来, position 归 0
    //   playerClosed (退出): 最终 position + duration, 写定结案
    const writeTick = (payload: unknown): void => {
      const p = payload as { filmId?: string; episodeIndex?: number; position?: number; source?: string } | null
      if (!p?.filmId) return
      // native 播放活跃 → 计入"观看中"(在线心跳)
      touchNativeWatching()
      historyStore.updateProgress(
        String(p.filmId),
        Number(p.episodeIndex ?? 0),
        Number(p.position ?? 0),
        undefined,
        p.source // 原生换源后同步历史片源
      )
    }
    jerocine.on('playerProgress', writeTick)
    jerocine.on('playerEpisodeChange', (payload) => {
      // 切集立即通知 web — 不等下次 5s tick. position=0 因为新集刚开始.
      const p = payload as { filmId?: string; episodeIndex?: number; fromIndex?: number; source?: string } | null
      if (!p?.filmId) return
      // 自动切集 = 上一集已播完(片尾跳过/自然播完): 清理上一集的播放记忆,
      // 避免倒数5分钟不记进度导致旧进度滞留(重开该集又从旧位置续播)
      if (p.fromIndex !== undefined && p.fromIndex !== p.episodeIndex) {
        void historyStore.clearEpisode(String(p.filmId), p.source, Number(p.fromIndex))
      }
      historyStore.updateProgress(String(p.filmId), Number(p.episodeIndex ?? 0), 0, undefined, p.source)
    })
    jerocine.on('playerClosed', (payload) => {
      const p = payload as {
        filmId?: string
        episodeIndex?: number
        position?: number
        duration?: number
        source?: string
        ended?: boolean
      } | null
      if (!p?.filmId) return
      // 播放完成: 清该集播放记忆(进度不应滞留), 不再写入
      if (p.ended) {
        void historyStore.clearEpisode(String(p.filmId), p.source, Number(p.episodeIndex ?? 0))
        return
      }
      historyStore.updateProgress(
        String(p.filmId),
        Number(p.episodeIndex ?? 0),
        Number(p.position ?? 0),
        Number(p.duration ?? 0), // 时长只在退出时落
        p.source
      )
    })

    // 原生播放器内改跳过参数 → 回写账号(跨设备记忆). intro/outro 秒, 0=不跳.
    jerocine.on('skipSettingChanged', (payload) => {
      const p = payload as { filmId?: string; intro?: number; outro?: number } | null
      if (!p?.filmId) return
      void import('@/composables/useSkipSettings').then(({ useSkipSettings }) => {
        const settings = useSkipSettings()
        const filmId = p.filmId as string
        settings.save(filmId, {
          intro: Math.max(0, Number(p.intro ?? 0)),
          outro: Math.max(0, Number(p.outro ?? 0)),
          // 原生播放器无总开关 UI: 沿用本剧既有开关态(默认启用), 不因改秒数把开关打开
          enabled: settings.get(filmId).enabled
        })
      })
    })

    // 原生播放器错误 → telemetry
    // Native 现在发的 payload:
    //   {code, errorCodeName, message, currentUrl, causeDetail,
    //    httpStatus, failedUrl, episodeIndex, relayFlagged, rawFlagged}
    // 之前只取 code+message, currentUrl 和 cause chain 直接丢了, 后台只看到模糊的
    // "PlayerError 3003: Source error" — 没法定位是 m3u8 索引层挂 还是 segment 层挂.
    jerocine.on('playerError', (payload) => {
      const p = payload as {
        code?: number
        errorCodeName?: string
        message?: string
        currentUrl?: string
        causeDetail?: string
        // 真实 HTTP 状态码(0 = 非 HTTP 类失败): 2004 只说明"非 2xx", 靠这个字段才能区分
        // 403(防盗链/签名过期) / 404(源站路径失效) / 429(限流) 三种完全不同的根因。
        httpStatus?: number
        failedUrl?: string
        episodeIndex?: number
        // 报错前是否已自愈过: 用于判断是不是"直连→中转→都失败"的死胡同场景。
        relayFlagged?: boolean
        rawFlagged?: boolean
      } | null
      const code = p?.code ?? '?'
      const name = p?.errorCodeName ?? ''
      const msg = p?.message ?? ''
      const status = p?.httpStatus ?? 0
      // 状态码直接进 Error message: 后台按 message 聚合即可按状态码分组, 无需另开字段查询。
      const statusSuffix = status > 0 ? ` [HTTP ${status}]` : ''
      telemetry.trackError(
        new Error(
          `PlayerError ${code}${name ? ' (' + name + ')' : ''}${statusSuffix}: ${msg}`
        ),
        'native-error',
        {
          nativeCode: p?.code,
          errorCodeName: p?.errorCodeName,
          httpStatus: status,
          // 自愈轨迹: 直连失败(0) / 已试过中转(1) / 已试过回退原始源(2)
          healStage:
            p?.relayFlagged && p?.rawFlagged ? 2 : p?.relayFlagged ? 1 : 0,
          episodeIndex: p?.episodeIndex,
          currentUrl: p?.currentUrl,
          // 真正 404/403 的那个 URL(脱敏后); 与 currentUrl 可能不同 ——
          // currentUrl 是 MediaItem 的地址, failedUrl 才是服务端拒绝的那个请求。
          failedUrl: p?.failedUrl,
          causeDetail: p?.causeDetail
        }
      )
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
        :key="r.fullPath"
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
