<script setup lang="ts">
/**
 * 播放页 PlayView
 *
 * 路由：/play?id=&source=&episode=&currentTime=
 *
 * 数据：filmApi.getPlayInfo({ id, playFrom, episode })
 *   响应：{ detail, current, currentPlayFrom, currentEpisode, relate }
 *
 * 本视图职责：
 *  1. 加载并渲染播放器（usePlayer + 原生 <video>）
 *  2. 标题行：影片名 / 当前集 / 标签 / 自动播放开关 / 下一集按钮
 *  3. EpisodeTabs 切换播放源 & 集数（不重建 player，仅 player.src(...)）
 *  4. RelatedList 相关推荐
 *  5. 键盘 / D-pad 快捷键（空格 暂停 / 左右 ±10s / 上下 音量 / Esc 返回）
 *  6. 历史记录写入（卸载 / beforeunload / 切换 episode 都写一次）
 *  7. 错误处理：API 失败 → BaseEmpty + 返回首页；视频源 error → on-page banner + 自动尝试下一个 source
 */

import {
  computed,
  nextTick,
  onMounted,
  onScopeDispose,
  ref,
  watch
} from 'vue'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { filmApi } from '@/api'
import type { PlayInfo, PlaySource } from '@/types/film'
import { usePlayer, resolutionLabel, isHlsSupported, prefetchLanesFor, NEXTTV_AD_SVG, NEXTTV_AUTOPLAY_SVG, NEXTTV_PARALLEL_SVG } from '@/composables/usePlayer'
import type Artplayer from 'artplayer'
import { setWebWatching } from '@/utils/onlineHeartbeat'
import { epidFor, derivedNumFor, indexByServerEpid, derivedNumSourceFor } from '@/utils/episodeKey'
import { pickEpisodeForMeasure } from '@/utils/measurePick'
import { usePlayerGestures } from '@/composables/usePlayerGestures'
import { useFilmHistory, buildPlayLink } from '@/composables/useFilmHistory'
import { BUFFER_PRESETS, NEXT_EP_PREFETCH_LEAD_S } from './bufferPresets'
import { useSkipSettings, normalizeSkipSec } from '@/composables/useSkipSettings'
import type { SkipConfig } from '@/composables/useSkipSettings'
import { useHistoryStore } from '@/stores/history'
import { useSiteStore } from '@/stores/site'
import { toast } from '@/api/http'
import { useViewMode } from '@/composables/useViewMode'
import { measureLine, speedLabel, orderSourcesForMeasure } from '@/composables/usePlaySpeedTest'
import { shouldStallFailover, pickStallTarget, STALL_THRESHOLD_MS } from '@/utils/stallFailover'
import { createEscalation, noteStallOnset, shouldStartBoost, startBoost, isBoosted, boostDeferringFailover, boostGraceRemainingMs, boostIdleExpired, stopBoost, lanesWithBoost, BOOST_IDLE_MS } from '@/utils/stallEscalation'
import { alignEpisode, canAutoSwitch } from '@/utils/episodeAlign'
import { useNetworkHint } from '@/composables/useNetworkHint'
import { useLocalLikes } from '@/composables/useLocalLikes'
import { useFavoriteStore } from '@/stores/favorite'
import { storeToRefs } from 'pinia'
import { normalizeDpadKey } from '@/utils/dpad'
import EpisodeTabs from '@/components/film/EpisodeTabs.vue'
import RelatedList from '@/components/film/RelatedList.vue'
import { useGridRowsLimit } from '@/composables/useGridRowsLimit'
import { useWebSettings } from '@/composables/useWebSettings'
import { useDanmaku, readDanmakuSettings, danmakuSpeedOf } from '@/composables/useDanmaku'
import BaseButton from '@/components/base/BaseButton.vue'
import BaseDialog from '@/components/base/BaseDialog.vue'
import BaseEmpty from '@/components/base/BaseEmpty.vue'
import BaseIcon from '@/components/base/BaseIcon.vue'
import BaseSwitch from '@/components/base/BaseSwitch.vue'
import BaseTag from '@/components/base/BaseTag.vue'
import posterFallback from '@/assets/play.svg'

/** 「片头时长(s) / 片尾时长(s)」两行的图标（原来两行是 selector 类型、只能拿到默认对勾图标，2026-11-06 换成语义图标） */
const JC_SKIP_INTRO_SVG =
  '<svg width="22" height="22" viewBox="0 0 24 24" xmlns="http://www.w3.org/2000/svg"><path d="M6 6h2v12H6zm3.5 6l8.5 6V6z" fill="currentColor"/></svg>'
const JC_SKIP_OUTRO_SVG =
  '<svg width="22" height="22" viewBox="0 0 24 24" xmlns="http://www.w3.org/2000/svg"><path d="M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z" fill="currentColor"/></svg>'

const route = useRoute()
const router = useRouter()
const { isMobile } = useViewMode()

/** PC(A方案)按钮"更多"展开态: 一行放不下的低频项收进这里 */
const moreActionsOpen = ref(false)
const historyStore = useHistoryStore()
const siteStore = useSiteStore()
// 弱网感知: 决定 player 初始化参数 + 错误重试策略
const { isSlow: isSlowNetwork } = useNetworkHint()
const favoriteStore = useFavoriteStore()
const { map: favoriteMap } = storeToRefs(favoriteStore)

/* ============ bilibili 三连操作条 ============ */

/** 点赞 — 走 useLocalLikes composable (后端无接口, localStorage 持久化) */
const likes = useLocalLikes()
const liked = computed(() => {
  const id = detail.value?.mid
  return id !== undefined ? likes.isLiked(id).value : false
})
const likeText = computed(() => (liked.value ? '已点赞' : '点赞'))
function toggleLike(): void {
  const id = detail.value?.mid
  if (id === undefined) return
  likes.toggle(id)
}

/** 收藏: 走真后端 (favoriteStore) */
const favorited = computed(() => {
  const id = detail.value?.mid
  return id !== undefined && !!favoriteMap.value[String(id)]
})
function toggleFavorite(): void {
  const d = detail.value
  if (!d) return
  void favoriteStore.toggle({
    id: String(d.mid),
    name: d.name,
    picture: d.cover,
    remarks: d.remarks,
    pid: d.pid,
    cid: d.cid
  })
}

/** 分享: 复制当前 URL 到剪贴板, 短暂展示"已复制"反馈 (优先用后台配置的 domain 拼绝对地址) */
const shareLabel = ref<string>('分享')
async function handleShare(): Promise<void> {
  const origin = siteStore.basic?.domain || (typeof window !== 'undefined' ? window.location.origin : '')
  const url = origin + (typeof window !== 'undefined' ? window.location.pathname + window.location.search : '')
  if (!url) return
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(url)
    } else {
      // fallback: 极老浏览器 / 非 secure context
      const t = document.createElement('textarea')
      t.value = url
      document.body.appendChild(t)
      t.select()
      document.execCommand('copy')
      document.body.removeChild(t)
    }
    shareLabel.value = '已复制'
    window.setTimeout(() => {
      shareLabel.value = '分享'
    }, 1800)
  } catch {
    shareLabel.value = '复制失败'
    window.setTimeout(() => {
      shareLabel.value = '分享'
    }, 1800)
  }
}

/** ---------- 数据状态 ---------- */
const loading = ref(true)
const loadError = ref<string>('')
const detail = ref<PlayInfo['detail'] | null>(null)
const relate = ref<PlayInfo['related']>([])
const { limitToRows } = useGridRowsLimit()
const visibleRelate = computed(() => limitToRows(relate.value))
/** 当前选中的播放源 ID（与 detail.sources[i].id 对应） */
const currentSourceId = ref<string>('')
/** 当前集索引 */
const currentEpisodeIndex = ref<number>(0)
/**
 * 自动连播开关 —— 统一存 useWebSettings(localStorage: jerocine:autoPlayNext),
 * 与 /settings 配置页共用同一份数据源。
 */
/** 缓冲档位 → preload 与"下一集预取提前量"（2026-11-25）。
 *  ⚠️ 必须在 usePlayer(...) 调用**之前**定义：preload 是 usePlayer 参数的一部分，
 *  在其后定义会触发 TDZ（Cannot access before initialization）。 */
// 缓冲档位预设与下一集预取提前量已抽到 ./bufferPresets（单一事实源，
// 便于测试锁住「文案 ⇄ 实际并发值」一致）。下面 import 见文件顶部。
const BUFFER_DEFAULT = BUFFER_PRESETS[1]
const bufferTier = useWebSettings().bufferTier
const bufferPreset = computed(() => BUFFER_PRESETS[bufferTier.value] ?? BUFFER_DEFAULT)
/** 缓冲档位的 selector 列表（勾选态跟随当前档位；变更后需 updateSettings 重建才移动勾）。 */
function bufferTierSelector(): { html: string; value: number; default: boolean }[] {
  return BUFFER_PRESETS.map((ps, i) => ({
    html: `${ps.label} · ${ps.desc}`,
    value: i,
    default: i === bufferTier.value
  }))
}

/** 卡顿自动并行缓存是否正在生效（由下方「卡顿看门狗」的状态机置位；见 utils/stallEscalation）。
 *  必须在 usePlayer(...) 调用前声明 —— prefetchLanes 是它的入参（TDZ）。 */
const laneBoost = ref(false)
/** 传给 usePlayer 的预取路数：用户档位映射的路数，并行缓存期至少 2 路（只抬不降） */
const prefetchLanes = computed(() => lanesWithBoost(prefetchLanesFor(bufferTier.value), laneBoost.value))

const { autoPlayNext, setAutoPlayNext, setBufferTier, autoParallelBuffer, setAutoParallelBuffer } = useWebSettings()
/** 切换自动连播并持久化 */
function toggleAutoPlayNext(): void {
  setAutoPlayNext(!autoPlayNext.value)
}
/** 切换「卡顿自动并行缓存」（播放器设置面板开关）并持久化 */
function toggleAutoParallelBuffer(): void {
  setAutoParallelBuffer(!autoParallelBuffer.value)
}
/** 视频源错误提示文本 */
const videoErrorMsg = ref<string>('')

/* ============ 弹幕（P0）============ */
/** 弹幕开关（用户级）—— 与 /settings 配置页共用 useWebSettings 单一数据源(localStorage jc-danmaku,
    2026-10-26 起默认关闭; 不进 webSettingsSnapshot 安卓契约, 见 useWebSettings 注释)。
    关闭时不调弹幕获取接口。 */
const { danmaku: danmakuEnabled, setDanmaku: setDanmakuEnabled } = useWebSettings()

/** 弹幕显示设置初始值（localStorage 持久化; 供 usePlayer 构造时映射为插件初始 config） */
const danmakuSettingsInit = readDanmakuSettings()

/** 实际生效 = 用户级开关（2026-10-30 起移动端同步开放：控制条提供弹幕开关/设置入口） */
const danmakuActive = computed(() => danmakuEnabled.value)
function toggleDanmaku(): void {
  setDanmakuEnabled(!danmakuEnabled.value)
  if (danmakuEnabled.value) {
    toast('info', '弹幕已开启')
  } else {
    toast('info', '弹幕已关闭')
  }
}

/** ---------- 派生 ---------- */
const currentSource = computed<PlaySource | null>(() => {
  if (!detail.value) return null
  return (
    detail.value.sources.find((s) => s.id === currentSourceId.value) ??
    detail.value.sources[0] ??
    null
  )
})

const currentEpisode = computed(() => {
  const src = currentSource.value
  if (!src) return null
  return src.episodes[currentEpisodeIndex.value] ?? src.episodes[0] ?? null
})

/** 当前集"原始片源直链"(未过滤); watch(currentSrc) 驱动 resolvePlaySrc 算出可播 playSrc。 */
const currentSrc = ref<string>('')

/**
 * 广告过滤开关 —— 统一存 useWebSettings(localStorage: jc-ad-filter, 默认开)。
 * 开启后, 若当前 src 是 m3u8: 浏览器抓 m3u8 → TS 内核绝对化+剔广告 → blob 清单播放;
 * 非 m3u8 (mp4 / flv 等) 不重写, 走原始 URL。
 * 与 /settings 配置页、安卓设置抽屉共用同一份 useWebSettings 状态。
 */
const { adFilter, setAdFilter } = useWebSettings()
/** 端侧 blob 过滤的前提: 播放器具备 MSE/HLS.js 能力(hls.js 自己抓流)。
 *  iPhone Safari 无 MSE(且无 ManagedMediaSource) → 原生 HLS, blob 清单直接解析失败
 *  → 无 HLS.js 能力设备走原始直链(不过滤)。 */
const hasHlsEngine = isHlsSupported() // 无 MSE 设备(iPhone 原生 HLS)播不了 blob 清单 → 原始直链(不过滤)
function toggleAdFilter(): void {
  setAdFilter(!adFilter.value)
}


/**
 * 广告过滤结果角标 (I-017, 常驻七态; 文案与安卓 AdFilterStatus 逐字对齐):
 *   off         = 过滤开关未开 → 「过滤未开启」
 *   unsupported = 非 m3u8 源(mp4 等无广告清单) → 「该源无需过滤」
 *   proxy       = 走服务端代理(云端取源/全量中转/端侧失败降级), 数量未知 → 「服务端过滤中」
 *   filtering   = 端侧过滤在途(抓清单+POST 未回, 结果未出) → 「广告过滤中」(2026-10-19 起,
 *                 此前该窗口角标整体隐藏, 不反映"正在过滤"的真实状态)
 *   clean       = 端侧过滤跑完但未检出 → 「未检出广告」
 *   filtered    = 端侧过滤检出并剔除 N 段 → 「已过滤 N 段广告」
 *   failed      = 端侧过滤链路整体失败(无结果), 已回退原始直链
 *                 (未过滤, 可能有广告) → 「过滤失败」(2026-10-19 起; 此前该兜底误复用
 *                 unsupported「该源无需过滤」, 与真实语义相反)
 *   nosupport   = 无 MSE 设备(iPhone Safari 等), 端侧 blob 清单不可播 → 「该源无需过滤」
 * 每次集/源切换由 resolvePlaySrc 重置, 常驻播放器右上角。
 */
interface AdFilterBadge {
  kind: AdFilterBadgeKind
  count: number
}
const adFilterBadge = ref<AdFilterBadge | null>(null)
const adBadgeText = computed(() => {
  const b = adFilterBadge.value
  if (!b) return ''
  return adFilterBadgeText(b.kind, b.count)
})

const reM3u8 = /\.m3u8(\?|#|$)/i

/* ============ Web 端侧混合广告过滤 (端侧抓流 → blob 清单播放) ============
 *
 * 2026-10-28 服务端 /v1/m3u8/filter/proxy/stream/stats 全线下线, 此函数**纯本地实现**:
 *   a. 浏览器 fetch(原始 m3u8) —— 浏览器没被地域封, 能拿到
 *   b. 本地 TS 内核 rewriteM3u8 剔广告 + 绝对化 (同 Kotlin PlayerAdFilterHelper + Go golden 夹具)
 *   c. 过滤后文本 → Blob → URL.createObjectURL → blob: URL 喂播放器 (绝对清单可直接播)
 *   d. 降级: fetch 失败 → 直接用原始直链(不过滤, 保证能播)。
 * 无服务端回退路径。
 *
 * effectiveSrc 由同步 computed 改为【异步求出】写入 playSrc ref(下方 resolvePlaySrc),
 * 由 watch(currentSrc + adFilter) 驱动, 用 token 防竞态(切集快时旧异步结果不回写)。
 */

/** 实际喂给 player 的可播 src(异步求出); usePlayer 监听此 ref 切换。 */
const playSrc = ref<string>('')
/** 片源已就绪标志(过滤落地/直链 commit 成功置位; 切集/切源/重算复位)。
 *  就绪后到播放器 canplay 之间是分片下载+起播缓冲窗口(国际链路可达数十秒),
 *  遮罩文案据此降档为"正在缓冲视频"(2026-10-25 用户报文案与阶段错位后新增)。 */
const playSrcReady = ref(false)
/** playSrc 的 mime(blob 清单同样是 hls, 仍报 application/x-mpegURL)。 */
const playSrcType = ref<string>('')
/** 当前持有的 blob: URL, 切集/卸载/重算前需 revoke 释放, 防内存泄漏。 */
let currentBlobUrl = ''
/** resolvePlaySrc 竞态令牌: 仅最新一次的异步结果允许回写 playSrc。 */
let playSrcToken = 0
/**
 * 端侧过滤在途请求控制器: 切集/切源时立即 abort 上一集仍在跑的
 * "抓 m3u8 + POST 过滤"链路(含 500ms 重试等待), 不让旧请求占着带宽拖慢新集。
 * token 负责"丢弃旧结果", abort 负责"终止旧请求" —— 两道都要。
 */
let srcAbortCtl: AbortController | null = null
/** 切集 seek + 续播参数: applyCurrentEpisodeToPlayer 写入, 供 armSeekOnce 读取(新源就绪时)。 */
let pendingResumeAt = 0
let pendingAutoPlay = false
/**
 * 切集互斥标志: selectEpisode 落地时置位, 直到新片源就绪(armSeekOnce 生效 / canplay)才解除。
 * 修复"连跳 2 集": 切集窗口(旧视频暂停→新源提交前)内, 旧视频残余的 timeupdate / ended
 * 事件会以"新集"的 key 再次通过去抖并触发 playNext → 再跳一集; 且第二次跳集会把旧播放头
 * 写进中间那集的独立历史(进度串集的根源)。互斥标志把整个窗口内的自动切集请求全部忽略。
 */
let switchInFlight = false
/** armSeekOnce 令牌: 每次切集递增, 保证只有最新一次 arming 的 seek+续播生效。 */
let seekArmToken = 0
/** 是否正在等待新片源: playSrc 实际变化(watch(playSrc))后清掉并触发一次 armSeekOnce。 */
let awaitingNewSource = false

/**
 * 自动连播冷却: 新片源就绪(切集落地/首次开播)后的 10 秒内, 忽略一切自动切集请求。
 * switchInFlight 只在 loadedmetadata/canplay 就绪事件时解除, 解除后个别源仍可能有
 * 残余 ended/timeupdate 迟到触发, 这 10 秒是就绪后的第二道防线。手动切集不受影响。
 */
const AUTO_NEXT_COOLDOWN_MS = 10000
let autoNextGuardUntil = 0

/**
 * 新片源就绪后 seek 到本集续播点 + 按需自动续播。
 * 由 watch(playSrc) 在每次切集(playSrc 实际变化)时调用一次; token 去重保证仅首个
 * loadedmetadata/canplay 生效, 且监听挂在"新源加载前", 故即便播放内核复用 MSE 不重发事件
 * 也能可靠 seek/续播, 不会卡在暂停态 0(复用播放器切 HLS 源的常见坑)。
 */
function armSeekOnce(): void {
  const myToken = ++seekArmToken
  const resumeAt = pendingResumeAt
  const autoPlay = pendingAutoPlay
  const skip = currentSkipConfig()
  const isIntroSkip = resumeAt <= 0 && skip.intro > 0
  let fired = false
  const offL = onPlayerEvent('loadedmetadata', run)
  const offC = onPlayerEvent('canplay', run)
  // video:playing 是"真正开始播放"的唯一可靠信号(canplay 在移动端 blob URL 上偶发不触发,
  // video:waiting 会在播放中反复触发故不能用作一次性就绪信号)。三选一先到的即触发 run。
  const offP = onPlayerEvent('playing', run)
  // 作废时也要解绑: token 失配(窗口内再次切集)后本组监听永不触发 run —— 不解绑则
  // 每次快速切集泄漏 3 个监听直到播放器销毁。
  let detached = false
  const detachAll = (): void => {
    if (detached) return
    detached = true
    offL()
    offC()
    offP()
  }
  function run(): void {
    if (fired || myToken !== seekArmToken) {
      detachAll()
      return
    }
    fired = true
    detachAll()
    switchInFlight = false // 新片源已就绪, 解除切集互斥
    autoNextGuardUntil = Date.now() + AUTO_NEXT_COOLDOWN_MS // 就绪后 10s 自动连播冷却
    // 就绪信号(loadedmetadata/canplay/playing 任一触发): 立即清除切集时挂起的 loading 态,
    // 露出新集画面。放在 seek/play 之前, 即便 player 此刻为空也不会让 loading 卡住。
    loading.value = false
    const p = player.value
    if (!p) return
    try {
      const duration = p.duration || 0
      if (import.meta.env.DEV) {
        console.debug('[PlayView][切集seek]', { resumeAt, duration, autoPlay })
      }
      // duration 未就绪 / 短视频(<5min) / 跳过位置已超末尾, 都不 seek
      if (duration && duration > 300 && resumeAt >= 0 && resumeAt < duration) {
        p.currentTime = resumeAt
        if (isIntroSkip) toast('info', `已跳过片头 ${skip.intro}s`)
      }
    } catch {
      // ignore
    }
    if (autoPlay) {
      try {
        void playerPlay()
      } catch {
        // ignore
      }
    }
  }
}

function revokeCurrentBlob(): void {
  if (currentBlobUrl) {
    try {
      URL.revokeObjectURL(currentBlobUrl)
    } catch {
      /* ignore */
    }
    currentBlobUrl = ''
  }
}

/**
 * 作废当前在途的播放源解析: 令牌 +1(旧结果一律不回写)并 abort 在途请求。
 * 切集/切源、离开播放页时调用 —— 上一集的过滤链路立刻停, 不再"在原状态等一段时间"。
 */
function cancelPendingResolve(): void {
  playSrcToken++
  srcAbortCtl?.abort()
  srcAbortCtl = null
}

/** 可中断的延时(过滤失败重试的 500ms 等待): abort 时立即 reject, 不白等。 */
function abortableDelay(ms: number, signal: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    if (signal.aborted) {
      reject(new DOMException('aborted', 'AbortError'))
      return
    }
    const t = window.setTimeout(() => {
      signal.removeEventListener('abort', onAbort)
      resolve()
    }, ms)
    function onAbort(): void {
      window.clearTimeout(t)
      reject(new DOMException('aborted', 'AbortError'))
    }
    signal.addEventListener('abort', onAbort, { once: true })
  })
}

/**
 * GET 原始清单文本。
 * signal: 切集/切源时 abort。
 */
async function fetchPlaylist(url: string, signal: AbortSignal): Promise<string> {
  const raw = await fetch(url, { cache: 'no-store', signal })
  if (!raw.ok) throw new Error(`fetch m3u8 ${raw.status}`)
  const text = await raw.text()
  if (!text) throw new Error('empty m3u8')
  return text
}

/**
 * 端侧本地过滤主链路: 逐层抓清单, **只有媒体列表(含分片, #EXTINF 判据)才本地过滤**。
 * master/媒体的判据用内容(#EXTINF, utils.hasMediaSegments, 与安卓 PlayerUrls 同款)而非
 * URL 扩展名: 变体地址不带 .m3u8 后缀的源按扩展名会被误判成媒体表, master 层被当媒体层
 * 过滤, 带广告的子表被播放器直连绕过(2026-10-19 修正)。
 * master 主表没有任何分片可剔(过滤的全部产出只是 URI 绝对化, 浏览器本来就会做)
 * → 免过滤直接下钻子表(2026-10-19 加速)。
 * bf 等源对不同 IP 可能返回 master 主表(分片在子表里), 故**跟随 master→子表逐层下钻**
 * (单清晰度 VOD 通常 1 层), 否则只过滤主表、带广告的子表会被播放器直连绕过。
 * 成功返回 { text: 最终(已过滤、已绝对化)清单文本, filtered: 剔除数 };
 * 抓取失败抛错(由 resolvePlaySrc 接住走直链)。服务端过滤已下线(2026-10-28), 无服务端回退。
 */
async function filterPlaylistChain(
  originalUrl: string,
  signal: AbortSignal
): Promise<{ text: string; filtered: number }> {
  let cur = originalUrl
  let lastRaw = ''
  for (let depth = 0; depth < 3; depth++) {
    lastRaw = await fetchPlaylist(cur, signal)
    const child = firstChildPlaylistUrl(lastRaw)
    if (child) {
      // master: 子表地址端侧自行绝对化(以前靠服务端过滤输出顺手做)
      cur = new URL(child, cur).href
      continue
    }
    // 媒体列表: 本地 TS 内核过滤(绝对化+三维判定一次完成)
    const r = rewriteM3u8(lastRaw, cur, { filterAds: true })
    return { text: r.text, filtered: r.filtered }
  }
  // 异常兜底: 3 层全是 master(病态源) → 最后一层也本地过滤
  const r = rewriteM3u8(lastRaw, cur, { filterAds: true })
  return { text: r.text, filtered: r.filtered }
}

/* ============ 端侧取源(client 模式)的下一集过滤结果缓存 ============
 * 片尾窗口把下一集"抓源+过滤"整个提前跑掉, 过滤文本存这里(key=原始清单 URL);
 * 自动切集时 resolvePlaySrc 缓存命中 → 直接 blob, 整个过滤窗口归零。
 * 与安卓 PlayerPrefetchHelper 同款加速器; TTL 10min 与安卓端预取 TTL
 * (PlayerSession.PREFETCH_TTL_MS)对齐(m3u8 防盗链 token 通常远长于此; 服务端过滤缓存
 * 已随 2026-10-28 下线, 无对齐对象)。离开播放页清空。 */
const FILTERED_TEXT_TTL_MS = 10 * 60_000
const filteredTextCache = new Map<string, { text: string; filtered: number; at: number }>()

function rememberFilteredText(url: string, text: string, filtered: number): void {
  filteredTextCache.set(url, { text, filtered, at: Date.now() })
}

function takeCachedFilteredText(url: string): { text: string; filtered: number } | null {
  const hit = filteredTextCache.get(url)
  if (!hit) return null
  if (Date.now() - hit.at > FILTERED_TEXT_TTL_MS) {
    filteredTextCache.delete(url)
    return null
  }
  return hit
}

function clearFilteredTextCache(): void {
  filteredTextCache.clear()
}

/** 由(已过滤、已绝对化的)清单文本创建可播 blob: URL —— resolvePlaySrc 的 client 路径终点。 */
function createFilteredBlob(text: string): string {
  return URL.createObjectURL(new Blob([text], { type: 'application/vnd.apple.mpegurl' }))
}

/**
 * 求出当前可播 src 并写入 playSrc(异步)。竞态由 token 保护: 快速切集时旧结果丢弃。
 *   - 非 m3u8 / adFilter 关 → 原始直链(同步路径)
 *   - adFilter 开 + m3u8 → 端侧混合过滤 blob; 失败降级服务端 proxy; 再失败原始直链
 */
async function resolvePlaySrc(originalUrl: string): Promise<void> {
  const token = ++playSrcToken
  // 上一集仍在跑的过滤链路立即停(abort 在途 fetch + 等待), 不与新集抢带宽
  srcAbortCtl?.abort()
  const ctl = new AbortController()
  srcAbortCtl = ctl
  const signal = ctl.signal
  // 旧 blob 先记下, 等新 src 写入后再 revoke(避免提前 revoke 导致正在播的清单失效)
  const prevBlob = currentBlobUrl
  currentBlobUrl = ''

  const commit = (url: string, type: string, isBlob: boolean): void => {
    // 复审项9: prevBlob 回收用 finally 统一覆盖所有 return 路径(含 abort/token 失配的
    // 直接 return —— 旧实现只在正常路径与不可达 stale 分支回收, A→B→C 连切仍漏 blobA)。
    // 此时旧源已被 pOld.reset() 卸载, prevBlob 无在用风险。
    try {
      if (token !== playSrcToken) {
        // 已被更新的请求取代: 本次产生的 blob 立即 revoke 防泄漏
        if (isBlob) {
          try {
            URL.revokeObjectURL(url)
          } catch {
            /* ignore */
          }
        }
        return
      }
      if (isBlob) currentBlobUrl = url
      playSrc.value = url
      playSrcReady.value = true
      playSrcType.value = type
    } finally {
      if (prevBlob && prevBlob !== url) {
        try {
          URL.revokeObjectURL(prevBlob)
        } catch {
          /* ignore */
        }
      }
    }
  }

  // 无 URL 不显示角标; 未开过滤/非 m3u8 源也给出原因说明(I-017 常驻反馈)
  if (!originalUrl) {
    adFilterBadge.value = null
    commit(originalUrl, '', false)
    return
  }
  if (!adFilter.value || !reM3u8.test(originalUrl)) {
    adFilterBadge.value = { kind: adFilter.value ? 'unsupported' : 'off', count: 0 }
    commit(originalUrl, '', false)
    return
  }

  // 无 HLS.js 能力的设备(iPhone Safari 等原生 HLS): blob 清单原生播放器解析不了,
  // 端侧过滤整体不可用, 服务端过滤已下线(2026-10-28) → 直接原始直链(不过滤)。
  // (必须在查 blob 缓存之前 —— 缓存的也是 blob, 原生设备一样播不了)
  if (!hasHlsEngine) {
    adFilterBadge.value = { kind: 'nosupport', count: 0 }
    commit(originalUrl, '', false)
    return
  }

  // adFilter 开 + m3u8: 端侧混合过滤 —— 先查预取缓存(片尾窗口提前过滤好的下一集),
  // 命中则直接 blob, 整个过滤窗口归零; 未命中才进入过滤(角标显「广告过滤中」, 结果落地回填)
  const cached = takeCachedFilteredText(originalUrl)
  if (cached) {
    commit(createFilteredBlob(cached.text), 'application/x-mpegURL', true)
    adFilterBadge.value = { kind: cached.filtered > 0 ? 'filtered' : 'clean', count: cached.filtered }
    return
  }
  adFilterBadge.value = { kind: 'filtering', count: 0 }
  try {
    const { text, filtered } = await filterPlaylistChain(originalUrl, signal)
    rememberFilteredText(originalUrl, text, filtered) // 供"切走再切回"与重试复用
    if (token !== playSrcToken) return
    commit(createFilteredBlob(text), 'application/x-mpegURL', true)
    // I-017: 角标常驻反馈过滤结果
    adFilterBadge.value = { kind: filtered > 0 ? 'filtered' : 'clean', count: filtered }
    return
  } catch {
    if (token !== playSrcToken) return
    // 端侧过滤失败重试一次(网络抖动/CORS 偶发失败, 避免直接降级导致过滤失效);
    // 切集 abort 会在 await/延时处立刻抛 AbortError, 由上方 token 检查丢弃。
    // 重试前再查一次缓存 —— 若预取恰好在失败间隙完成, 直接用预取结果, 不再白跑。
    try {
      await abortableDelay(500, signal)
      if (token !== playSrcToken) return
      const retry = takeCachedFilteredText(originalUrl) ?? (await filterPlaylistChain(originalUrl, signal))
      if (token !== playSrcToken) return
      rememberFilteredText(originalUrl, retry.text, retry.filtered)
      commit(createFilteredBlob(retry.text), 'application/x-mpegURL', true)
      adFilterBadge.value = { kind: retry.filtered > 0 ? 'filtered' : 'clean', count: retry.filtered }
      return
    } catch {
      if (token !== playSrcToken) return
    }
    // 重试也失败(抓源失败/源不可达) → 原始直链不过滤(角标「过滤失败」), 不阻塞播放
    adFilterBadge.value = { kind: 'failed', count: 0 }
    commit(originalUrl, '', false)
  }
}

/* ============ 线路测速 (实测各源"当前集"每 5 秒内容需要多少 ms 下载完, 选余量最大的线路) ============
 * 测速实现在公共模块 usePlaySpeedTest(与后台采集页「测播放」共用), 这里只管结果展示。
 * 2026-12-28 改口径：旧口径只量首片 TTFB（几百 ms 的源实际播起来更卡），现在量「中间分片整片
 * 下完耗时」按分片时长归一 → 每 5 秒内容的下载成本(ms)，越小越有余量（见模块头注释）。 */
const lineSpeeds = ref<Record<string, number>>({}) // 每 5 秒内容下载耗时 ms; -1=失败/无 m3u8
const testingLines = ref(false)
/**
 * 已静默测过速的键：`mid:epid`（无 epid 时退 `mid:index`）。
 *
 * 为什么带集（2026-12-11 用户要求「按当前集测」）：线路快慢是**分片级**的，
 * 不同集的 CDN 节点/切片可能完全不同。旧实现每片只测一次，换集后展示的仍是
 * 首集那次的排名 —— 用户看到「最快线路」与实际当前集的表现对不上。
 */
let speedTestedKey: string | null = null

const fastestLineId = computed(() => {
  let id = ''
  let best = Infinity
  for (const k in lineSpeeds.value) {
    const v = lineSpeeds.value[k]
    if (v === undefined || v < 0) continue
    if (v < best) {
      best = v
      id = k
    }
  }
  return id
})

/** 当前源测速前「等不在缓冲」的上限（ms）—— 缓冲一直不恢复也不无限等 */
const CURRENT_MEASURE_IDLE_WAIT_MS = 5000

/**
 * 等播放「不在缓冲」再继续（最多 maxMs）。当前源测速前用：当前源正被前台播放占着带宽，
 * 卡着缓冲时测它既抢带宽又测不准（2026-12-29 用户口径：当前源延后测速）。
 */
function waitNotBuffering(maxMs: number): Promise<void> {
  if (!buffering.value) return Promise.resolve()
  return new Promise<void>((resolve) => {
    let stop: (() => void) | undefined
    let settled = false
    const finish = (): void => {
      if (settled) return
      settled = true
      window.clearTimeout(timer)
      stop?.()
      resolve()
    }
    const timer = window.setTimeout(finish, maxMs)
    stop = watch(buffering, (b) => {
      if (!b) finish()
    })
  })
}

async function testLines(quiet = false): Promise<void> {
  if (!detail.value || testingLines.value) return
  const sources = detail.value.sources
  if (!sources.length) return
  testingLines.value = true
  const epIdx = currentEpisodeIndex.value
  // 当前集 epid：跨源选「同一集」的唯一可靠依据（各源集数/起始不同，下标会错位）
  const curEpid = danmakuEpid.value
  try {
    // 2026-12-29 用户口径：当前源**延后到最后**测（并等不缓冲）—— 测它要下 256KB，会与前台
    // 视频缓冲抢带宽；其它源与当前源带宽各自独立（瓶颈在源侧不在端侧网速），不用错峰。
    // 限并发 2 逐线路测（保守上限, 不把源站/端侧连接打满）; 其它源不用错峰 —— 瓶颈在源侧带宽,
    // 不在端侧网速（2026-12-29 用户口径）。
    const ordered = orderSourcesForMeasure(sources, currentSourceId.value)
    const results = await pMap(
      ordered,
      async (s) => {
        const ep = pickEpisodeForMeasure(s.episodes, epIdx, curEpid)
        if (!ep) return { id: s.id, ms: -1 }
        if (s.id === currentSourceId.value) await waitNotBuffering(CURRENT_MEASURE_IDLE_WAIT_MS)
        return { id: s.id, ms: await measureLine(ep.link) }
      },
      2
    )
    const map: Record<string, number> = {}
    for (const r of results) map[r.id] = r.ms
    lineSpeeds.value = map
    if (quiet) return // 看门狗后台补测: 不弹提示, 结果只供决策
    const ok = results.filter((r) => r.ms >= 0).sort((a, b) => a.ms - b.ms)
    if (ok.length) {
      const name = sources.find((s) => s.id === ok[0]!.id)?.name ?? ''
      toast('success', `播放测速完成, 最快线路: ${name}（${speedLabel(ok[0]!.ms)}）`)
    } else {
      toast('warning', '播放测速完成, 当前集无可用 m3u8 线路')
    }
  } finally {
    testingLines.value = false
  }
}

/** 限并发 map(保序): 测速专用小工具 */
async function pMap<T, R>(items: T[], fn: (item: T) => Promise<R>, concurrency: number): Promise<R[]> {
  const out = new Array<R>(items.length)
  const queue = items.map((item, i) => ({ item, i }))
  async function worker(): Promise<void> {
    while (queue.length) {
      const next = queue.shift()
      if (!next) return
      out[next.i] = await fn(next.item)
    }
  }
  await Promise.all(Array.from({ length: Math.min(concurrency, items.length) }, worker))
  return out
}

/** 一键切到最快线路 */
function switchToFastest(): void {
  if (fastestLineId.value && fastestLineId.value !== currentSourceId.value) {
    changeSource(fastestLineId.value)
  }
}

/**
 * Web 端: currentSrc(原始片源直链) 变化 → 异步求出可播 src 写入 playSrc。
 * 端侧过滤是异步的(await fetch), 这里集中触发, 不在 applyCurrentEpisodeToPlayer 里同步算。
 */
watch(currentSrc, (url) => {
  void resolvePlaySrc(url)
})

/**
 * 切集: playSrc 实际变化(新片源已提交)后才 arming 一次 seek+续播。
 * 关键: 监听必须挂在"新源加载前" —— 这里在 playSrc 变化时触发, 而 usePlayer 的
 * watch(playSrc) 在其后才 player.src(new), 故下方 armSeekOnce 注册的 loadedmetadata/canplay
 * 必然能捕获新源就绪事件, 避免播放内核复用 MSE 不重发事件导致卡在暂停态 0。
 * 仅切集(awaitingNewSource)才走此路径; adFilter 切换由自身逻辑处理, 不冲突。
 */
watch(playSrc, () => {
  if (awaitingNewSource) {
    awaitingNewSource = false
    armSeekOnce()
  }
})

/**
 * adFilter 切换: 抓当前 currentTime → 重算 playSrc(端侧过滤/原始切换) → 新 src 起播后
 * seek 回原位置, 体感无中断。
 */
watch(adFilter, () => {
  // 仅 m3u8 源会因开/关过滤实际切换 playSrc(blob/proxy/直链), 非 m3u8 切换是 no-op, 无需补 seek。
  const willChangeSrc = !!currentSrc.value && reM3u8.test(currentSrc.value)
  // P3-14(复审项14): 重算期间给阻塞反馈 —— 旧实现画面冻结在旧帧无 spinner, 用户以为卡死连点。
  // 就绪后由现有 loadedmetadata/canplay 链路解除。
  if (willChangeSrc) {
    loading.value = true
    playSrcReady.value = false
  }
  const resume = playerReady.value && player.value ? playerCurrentTime.value : 0
  // 重算可播 src; playSrc 变化驱动播放器重载
  void resolvePlaySrc(currentSrc.value)
  if (!willChangeSrc || resume <= 0) return
  // 新 src 起播后 seek 回原位置, 体感无中断
  const off = onPlayerEvent('loadedmetadata', () => {
    const p = player.value
    if (!p) return
    try {
      p.currentTime = resume
      void playerPlay()
    } catch {
      /* ignore */
    }
    off()
  })
})

const hasNext = computed(() => {
  const src = currentSource.value
  if (!src) return false
  return currentEpisodeIndex.value < src.episodes.length - 1
})

const hasPrev = computed(() => currentEpisodeIndex.value > 0)

const tagList = computed<string[]>(() => {
  if (!detail.value) return []
  const d = detail.value
  const tags: string[] = []
  if (d.cName) tags.push(d.cName)
  if (d.classTag) {
    for (const t of String(d.classTag).split(',')) {
      const v = t.trim()
      if (v) tags.push(v)
    }
  }
  if (d.year) tags.push(String(d.year))
  if (d.area) tags.push(String(d.area))
  return tags.slice(0, 6)
})

const filmId = computed(() => String(route.query.id ?? ''))

/** 已观看链接：基于 history store 推算（同 source 中 0..episodeIndex 全部视为已观看） */
const watchedLinks = computed<string[]>(() => {
  if (!detail.value) return []
  const id = String(detail.value.mid)
  const rec = historyStore.get(id)
  if (!rec || !rec.source) return []
  const src = detail.value.sources.find((s) => s.id === rec.source)
  if (!src) return []
  const upto = Math.max(0, rec.episodeIndex ?? 0)
  return src.episodes.slice(0, upto + 1).map((e) => e.link)
})

/** ---------- 播放器 ---------- */
const playerEl = ref<HTMLDivElement | null>(null)
const {
  init: initPlayer,
  dispose: disposePlayer,
  play: playerPlay,
  pause: playerPause,
  seekBy: playerSeekBy,
  setVolume: playerSetVolume,
  load: playerLoad,
  enterTempRate,
  exitTempRate,
  on: onPlayerEvent,
  player,
  paused,
  buffering,
  videoSize,
  currentTime: playerCurrentTime,
  ready: playerReady,
  updateSettings
} = usePlayer({
  src: playSrc,
  type: playSrcType,
  poster: ref<string | undefined>(posterFallback),
  autoplay: false,
  volume: 0.6,
  // 档位含真 1.3 而非 1.25：ArtPlayer 渲染倍速标签是 `rate.toFixed(1)`，
  // 1.25 会显示成 "1.3"（看到的 1.3 ≠ 实际的 1.25）。改库/自建面板都要耦合
  // 它的内部 setting 实现，故用真 1.3 让显示与实际一致（2026-12-11 定）。
  playbackRates: [0.5, 1.0, 1.3, 1.5, 2.0],
  // 弱网友好默认: preload metadata 而非 auto, 起播更快; 弱网时启用 hls.js 低带宽预设
  preload: bufferPreset.value.preload,
  lowBandwidth: isSlowNetwork.value,
  // 卡顿自动并行缓存：路数覆写（平时 = 档位路数；并行缓存期至少 2 路）
  prefetchLanes,
  // I-018: 控制条「下一集」图标入口(所有模式注册; 移动端非全屏由 CSS 隐藏, 见 .jc-player--mobile)
  nextEpisode: { onClick: () => playNext(undefined) },
  // 方案 §C7: 控制条「选集」按钮(右侧区列表图标) → 打开 Teleport 全屏选集面板。
  // 按钮显隐不在此控制(构造期不知全屏态), 非全屏由样式按 art 根类(art-fullscreen/art-fullscreen-web)隐藏
  episodePicker: {
    open: openEpisodePicker,
    // 建播放器时求值(此时 detail 已就绪)：整片只有一集且只有一个源 → 无内容可选，不挂该按钮
    shouldMount: () => hasEpisodeChoice.value
  },
  // 弹幕插件(nextTV 同款引擎): 控制条中部开关 + 弹幕设置面板由插件原生提供。
  // 初始 danmuku 空数组, 数据由 useDanmaku 装载后 plugin.load(); 显示设置映射见 useDanmaku.applyPluginSettings。
  danmuku: {
    danmuku: [],
    speed: danmakuSpeedOf(danmakuSettingsInit.speed),
    opacity: danmakuSettingsInit.opacity,
    fontSize: danmakuSettingsInit.fontSize > 0 ? danmakuSettingsInit.fontSize : 23,
    // margin = [顶部间距, 底部偏移]；取值必须落在**插件自带** MARGIN 档位表上
    // （[10,'75%'] / [10,'50%'] / [10,'25%'] / [10,10]），顶部固定 10px、满屏档用像素 10。
    // 2026-11-06 按插件契约对齐：不再覆写插件的 SPEED/MARGIN 档位表 ——
    // 插件 SPEED 自带 [10,7.5,5,2.5,1] 五档，已在 useDanmaku.danmakuSpeedOf 里逐值对齐（否则面板渲染「未知」）；
    // OPACITY/FONT_SIZE 插件本就是连续滑条（steps 为空），不需要档位表。
    margin: [10, danmakuSettingsInit.area >= 1 ? 10 : `${Math.round((1 - danmakuSettingsInit.area) * 100)}%`],
    antiOverlap: danmakuSettingsInit.antiOverlap,
    // 发射器(自己发弹幕)关: 站点只读弹幕, 无发送后端
    emitter: false,
    synchronousPlayback: true,
    // 装载前过滤: 超长文本(搬运字幕/广告尾缀)直接丢弃; 上限对齐聚合源单条常见最大长度
    filter: (d) => d.text.length <= 100
  },
  // 原生显示设置面板(nextTV 范式): 过滤广告/自动连播/跳过片头片尾收进播放器自带齿轮面板
  // （「弹幕」开关 2026-11-06 已从本面板移除 —— 控制条上插件自带的 .apd-toggle 就是同一个开关，两处并存属重复入口）
  // ⚠️ 必须写成 getter：对象字面量在 **setup 期** 求值，而下面用到的 skipCfgOf()/mountSkipNumControl()
  //    依赖 setup 更晚才声明的 skipSettings 等；直接写值会踩 TDZ
  //    （两次实测：Cannot access 'skipSettings' / 'SKIP_SEC_OPTIONS' before initialization）。
  //    getter 会推迟到 usePlayer 真正读 opts.settings 时（= 建播放器，此时 detail 已就绪）再求值。
  get settings() {
    // 注意：这里**没有**「弹幕」开关 —— 控制条上插件自带的 `.apd-toggle` 就是同一个开关，
    // 两处并存属重复入口（2026-11-06 用户要求去掉显示设置浮窗里的那一份）。
    return [
    {
      name: 'jc-buffer-tier',
      html: '缓冲档位',
      tooltip: bufferPreset.value.label,
      selector: bufferTierSelector(),
      onSelect: (sel: { value?: unknown }) => {
        setBufferTier(Number(sel.value))
        updateSettings({
          name: 'jc-buffer-tier',
          tooltip: `${bufferPreset.value.label} · ${bufferPreset.value.desc}`,
          selector: bufferTierSelector()
        } as Parameters<typeof updateSettings>[0])
        return bufferPreset.value.label
      }
    },
    {
      // 卡顿自动并行缓存（2026-12-28）：短时间多次卡顿 → 自动抬预取路数；此处可手动关
      name: 'jc-auto-parallel-switch',
      html: '自动并行缓存',
      icon: NEXTTV_PARALLEL_SVG,
      tooltip: autoParallelBuffer.value ? '已开启' : '已关闭',
      switch: autoParallelBuffer.value,
      onSwitch: () => {
        toggleAutoParallelBuffer()
        return autoParallelBuffer.value
      }
    },
    {
      name: 'jc-ad-filter-switch',
      html: '过滤广告',
      icon: NEXTTV_AD_SVG,
      tooltip: adFilter.value ? '已开启' : '已关闭',
      switch: adFilter.value,
      onSwitch: () => {
        toggleAdFilter()
        return adFilter.value
      }
    },
    {
      name: 'jc-autoplay-switch',
      html: '自动连播',
      icon: NEXTTV_AUTOPLAY_SVG,
      tooltip: autoPlayNext.value ? '已开启' : '已关闭',
      switch: autoPlayNext.value,
      onSwitch: () => {
        toggleAutoPlayNext()
        return autoPlayNext.value
      }
    },
    // —— 跳过片头片尾（2026-11-06 从「更多」面板迁入，3 行）——
    // ⚠️ 本数组在 **setup 期** 就被求值（usePlayer 的 opts 字面量），而 `skipSettings` 声明在下方，
    //    这里**绝不能**调 skipCfgOf()/skipSettings（会踩 TDZ：Cannot access before initialization）。
    //    故初值只写静态/模块级常量；本片真实配置由 syncSkipSettingsUI() 在播放器就绪时重建刷新。
    {
      name: 'jc-skip-switch',
      html: '跳过片头片尾',
      tooltip: '自动跳过片头与片尾',
      switch: skipCfgOf().enabled,
      onSwitch: () => {
        const cfg = skipCfgOf()
        const next = { ...cfg, enabled: !cfg.enabled }
        applySkipCfg(next)
        return next.enabled
      }
    },
    {
      name: 'jc-skip-intro',
      html: '片头时长(s)',
      // 必须是「button」类型（有 onClick 即 button）：selector 类型且 selector 为空时，点行会走
      // Setting.check() → `t.$parent.tooltip = t.html`，而**顶层设置项的 $parent 是 undefined**
      // → 实测报「Cannot set properties of undefined (setting 'tooltip')」；button 类型只写项自身的
      // t.tooltip（有 setter），不碰 $parent。另外也只有在 button/switch/range 下 artplayer 才会用
      // 我们给的 icon（selector 类型一律渲染默认对勾）。
      icon: JC_SKIP_INTRO_SVG,
      onClick: () => '',
      mounted: (_row, item) => {
        skipIntroRowEl = (item as unknown as { $item?: HTMLElement }).$item ?? null
        if (skipIntroRowEl) mountSkipNumControl(skipIntroRowEl, 'intro')
        syncSkipSettingRows()
      }
    },
    {
      name: 'jc-skip-outro',
      html: '片尾时长(s)',
      icon: JC_SKIP_OUTRO_SVG,
      onClick: () => '',
      mounted: (_row, item) => {
        skipOutroRowEl = (item as unknown as { $item?: HTMLElement }).$item ?? null
        if (skipOutroRowEl) mountSkipNumControl(skipOutroRowEl, 'outro')
        syncSkipSettingRows()
      }
    }
    ] as Artplayer['option']['settings']
  },
  // 移动端: 隐藏画中画/网页全屏按钮(屏幕小、手势已覆盖, 节省控制条空间)
  isMobile: isMobile.value
})

// 在线心跳 watching 信号: 播放器播放状态实时置位(暂停/结束即回落)。
watch(paused, (v) => setWebWatching(!v))

/* ============ 弹幕（artplayer-plugin-danmuku, nextTV 同款引擎） ============
 * 渲染层/控制条开关/弹幕设置面板全部由插件托管; 本层只喂数据 + 用户级开关持久化。 */
// v2(2026-11-07): 全部源的集名 → 桥接归一期号(§5.1) → 当前集 epid/A2 期号。
// 心动9 型（lz 纯日期 + bf/sn 期号+日期）：lz 集经桥接得期号, 跨源同集 epid 串相等。
const allEpisodeTitles = computed(() =>
  (detail.value?.sources ?? []).flatMap((s) => s.episodes.map((e) => e.episode))
)
/** 当前集 epid: **优先用服务端派生表下发的 `epid`**（P1-1b；方案 §4.6 过渡期口径）；
 *  缺失（未派生/未装配/老接口）⇒ **回退实时解析** ⇒ 行为与改动前一致。 */
const danmakuEpid = computed(
  () => currentEpisode.value?.epid || epidFor(currentEpisode.value?.episode ?? '', allEpisodeTitles.value)
)
/** A2 现算期号: 0 = 未提供（剧不传, 后端行为不变） */
const danmakuEpNum = computed(() => derivedNumFor(currentEpisode.value?.episode ?? '', allEpisodeTitles.value))
/** P1-3: 期号来源（self|bridge|anchor|none）—— 随 `epk` 的 `from=` 上报，供 P1-1 落库统计（不参与身份） */
const danmakuNumSource = computed(() =>
  derivedNumSourceFor(currentEpisode.value?.episode ?? '', allEpisodeTitles.value)
)
const danmaku = useDanmaku({
  mid: computed(() => detail.value?.mid),
  // 聚合弹幕按标题匹配: 影片名 + 年份 + 集号
  title: computed(() => detail.value?.name ?? ''),
  year: computed(() => detail.value?.year),
  episode: computed(() => currentEpisodeIndex.value + 1),
  // 集名（可选）：后端据此按「同日期/同期号 + 同变体」对集（综艺类集序号与弹幕库期号会错位）
  episodeName: computed(() => currentEpisode.value?.episode ?? ''),
  // v2(2026-11-07): 当前集 epid（触发必有, 期号经他源桥接归一）与现算期号（A2）。
  // 池键随 epid 跨源同集相等 → 切源不再重拉; epNum 传给后端键匹配（纯日期形态也能对上）。
  epid: danmakuEpid,
  epNum: danmakuEpNum,
  // P1-3: 期号来源（写进 epk 的 from= 段，供服务端 P1-1 落库统计）
  epNumSource: danmakuNumSource,
  player,
  // 实际生效 = 用户级; 任一变化触发 useDanmaku watch 重载
  enabled: danmakuActive,
  // 插件控制条上的 .apd-toggle 与本开关是同一个: 插件侧变更回写应用开关,
  // 否则"关了弹幕"只隐藏图层, 换集/拖进度仍会继续拉流。
  onEnabledChange: setDanmakuEnabled
})
const danmakuState = danmaku.danmuState

/** 本集无弹幕（2026-11-06 用户要求）：弹幕库无此作品/此集，或匹配到但弹幕为空 —— 两者对用户是同一件事。
 *  后端聚合接口对"找不到"目前返回 404（unsupported），"匹配到但空"返回 200+空（empty）—— 这里统一处理，
 *  等后端把"找不到"也统一成 200+空之后，本判定无需改动。 */
const danmuNone = computed(
  () => danmakuState.value === 'unsupported' || danmakuState.value === 'empty'
)
/** 有弹幕、但用户把弹幕关掉了 → 隐藏设置按钮（开关保留，方便再打开） */
const danmuOff = computed(() => !danmuNone.value && !danmakuActive.value)
/** 结果未回（用户开着弹幕，但本集弹幕结果还没拿到：idle/loading）→ 两个按钮**先不显示**，
 *  等拿到结果再按 danmuNone/danmuOff 两条规则显隐（2026-11-06 用户要求）。
 *  注：用户主动关掉弹幕时 state 也是 idle，但那时 danmakuActive=false → 不在 pending 内，
 *  开关照常显示，用户才能从播放器把弹幕再打开。 */
const danmuPending = computed(
  () => danmakuActive.value && (danmakuState.value === 'idle' || danmakuState.value === 'loading')
)

/** 本集无弹幕时：置灰的弹幕开关/设置按钮**不允许点击、也不能弹出面板**。
 *  用捕获阶段拦掉并阻止冒泡（不能靠 pointer-events:none —— 那会连带让 title 悬停提示失效）。 */
function onWrapClickCapture(e: MouseEvent): void {
  if (!danmuNone.value) return
  const t = e.target as HTMLElement | null
  if (t?.closest('.apd-toggle') || t?.closest('.apd-config')) {
    e.preventDefault()
    e.stopPropagation()
  }
}

/** 本集无弹幕时给插件的弹幕开关/设置按钮挂原生 title 提示（插件 DOM 由插件渲染，只能就近改属性） */
watch(danmuNone, (none) => {
  const root = playerEl.value
  if (!root) return
  root.querySelectorAll<HTMLElement>('.apd-toggle, .apd-config').forEach((el) => {
    if (none) el.setAttribute('title', '本集无弹幕')
    else el.removeAttribute('title')
  })
})

/** R4 外部同步: 过滤广告/自动连播状态变化时, 同步更新 ArtPlayer 原生 settings 面板对应项的
 *  switch 勾选态与 tooltip 文案。触发源: 面板齿轮开关/onSwitch 路径 + 此处外部 watch 路径(设置页/
 * 更多菜单点击已删, 剩余可能来自其他组件/页面切换等)。
 *  （弹幕那一项已随「去掉重复弹幕开关」移除，故不再有 danmakuEnabled 的同步 watch。）
 *
 * 每项 watch 只做 switch+tooltip 透传; setting.update({name, switch, tooltip}) 内部走
 * Object.assign(option, newItem) + remove + add, 会重绘该 DOM 节点。 */
watch(adFilter, (v) => {
  updateSettings({ name: 'jc-ad-filter-switch', switch: v, tooltip: v ? '已开启' : '已关闭' })
}, { flush: 'post' })
watch(autoPlayNext, (v) => {
  updateSettings({ name: 'jc-autoplay-switch', switch: v, tooltip: v ? '已开启' : '已关闭' })
}, { flush: 'post' })
watch(autoParallelBuffer, (v) => {
  updateSettings({ name: 'jc-auto-parallel-switch', switch: v, tooltip: v ? '已开启' : '已关闭' })
  // 手动关掉 → 立刻退出并行缓存（不等空闲超时），回到用户档位路数
  if (!v && laneBoost.value) endLaneBoost()
}, { flush: 'post' })

/**
 * 弹幕入口三态（用户要求 2026-10-25: 该片不支持 / 没查到 / 加载失败, 都要有显示, 不许静默）:
 *   可用（ready/loading/idle+开关）→ 正常开关;
 *   不可用（unsupported/empty/failed）→ 按钮置灰但仍显示, 点击给原因; failed 可重试。
 * 不用 disabled 属性: TV 遥控器焦点会跳过禁用按钮, 用户看不到原因 —— aria-disabled + 点击反馈。
 */
const danmakuUnavailable = computed(
  () =>
    danmakuState.value === 'unsupported' ||
    danmakuState.value === 'empty'
)
const danmakuHint = computed(() => {
  switch (danmakuState.value) {
    case 'unsupported':
      return '该片暂无弹幕源'
    case 'empty':
      return '未找到弹幕内容'
    case 'failed':
      return '弹幕加载失败, 点击重试'
    default:
      return ''
  }
})
/** 弹幕入口点击（三态分流：加载失败→重试 / 不可用→给原因 / 否则开关）。
 *  2026-11-06 起显示设置浮窗里那份「弹幕」开关已移除 → 本函数**当前无调用方**，
 *  保留是因为它承载「失败可重试」「不可用给出原因」两段分流逻辑，
 *  后续若要给控制条 `.apd-toggle` 接同样分流可直接复用。 */
function onDanmakuEntryClick(): void {
  // failed: 直接重试装载（提示文案即「弹幕加载失败, 点击重试」）
  if (danmakuState.value === 'failed') {
    danmaku.reload()
    return
  }
  // 不可用(unsupported/empty): 给原因, 不静默
  if (danmakuUnavailable.value) {
    toast('info', danmakuHint.value)
    return
  }
  toggleDanmaku()
}

/** ---------- 历史记录 ---------- */
/** #4: 倒数 5 分钟内不记录播放记忆 —— 看完/退出在片尾附近时, 不写进度,
 * 避免下次打开直接 resume 到片尾。短视频(<=5min)不适用, 否则永远不记录。 */
const NO_RECORD_TAIL_SEC = 300

const { flush: flushHistory } = useFilmHistory({
  collect: () => {
    if (!detail.value || !currentEpisode.value) {
      return null
    }
    // P0 守卫: player 已 dispose(onBeforeUnmount 的二次 flush)时 playerCurrentTime 已被
    // 复位为 0 —— 此时写入会把 onBeforeRouteLeave flush 的正确进度覆盖成 0(续播失效)。
    // player 活着才collect(片尾保护在下方, 依赖 p.duration)。
    if (!player.value) {
      return null
    }
    // #4: 临近片尾(倒数 5 分钟内)不写历史。
    // duration 一并写进历史：此前 web 侧 collect 不带 duration → progressPercent(currentTime, undefined)=0
    // → 首页「继续观看」的进度条大量不显示（2026-12-19 用户反馈）。
    let duration = 0
    try {
      const p = player.value
      const raw = Number(p?.duration ?? 0)
      duration = Number.isFinite(raw) && raw > 0 ? raw : 0
      if (duration > NO_RECORD_TAIL_SEC) {
        const remaining = duration - (p?.currentTime ?? 0)
        if (remaining <= NO_RECORD_TAIL_SEC) return null
      }
    } catch {
      /* ignore */
    }
    const link = buildPlayLink({
      id: detail.value.mid,
      source: currentSourceId.value,
      episodeIndex: currentEpisodeIndex.value,
      currentTime: playerCurrentTime.value
    })
    return {
      id: String(detail.value.mid),
      name: detail.value.name,
      link,
      episode: currentEpisode.value.episode,
      picture: detail.value.cover,
      source: currentSourceId.value,
      episodeIndex: currentEpisodeIndex.value,
      currentTime: Math.floor(playerCurrentTime.value),
      // 视频总时长(秒): 继续观看/历史页的进度条按它算百分比; 拿不到就不写(不造数)
      ...(duration > 0 ? { duration: Math.floor(duration) } : {}),
      pid: detail.value.pid,
      cid: detail.value.cid,
      // U6（2026-11-11 拍板按 c）：写历史**只上报服务端下发的 epid** —— 端侧不再产出自己那套
      // （`epidFor` 不含锚点，与落库口径 `EpidFor`(含锚点) 是两种变体，并存会让"按 epid 续播"对不上）。
      // 服务端未派生 ⇒ 空串 ⇒ 服务端按 H4 规则保留/清空，续播自然回退 episodeIndex。
      // 注：弹幕**池键**（`danmakuEpid`）仍保留本地回退 —— 它是内存键、不落库，且未派生时必须有个稳定值。
      epid: currentEpisode.value?.epid ?? '',
      // 影片自身更新状态(HD / 更新至 N 集): 供首页"继续观看"卡左下角像普通影片卡一样展示
      remarks: detail.value.remarks
    }
  }
})

/** ---------- 数据加载 ---------- */
async function loadPlayInfo(): Promise<void> {
  const id = String(route.query.id ?? '')
  const playFrom = String(route.query.source ?? '')
  const episode = String(route.query.episode ?? '0')

  if (!id) {
    loadError.value = '缺少影片 ID'
    loading.value = false
    return
  }

  loading.value = true
  loadError.value = ''
  videoErrorMsg.value = ''

  try {
    const data: PlayInfo = await filmApi.getPlayInfo({
      mid: id,
      source: playFrom,
      episode: Number(episode) || 0
    })
    if (!data || !data.detail) {
      loadError.value = '播放信息为空'
      loading.value = false
      return
    }
    detail.value = data.detail
    // 页面标题带影片名(路由 meta 固定"播放"): 供在线明细后台直接看到"在看什么"
    document.title = `${data.detail.name} - ${siteStore.basic?.siteName || 'Jerocine'}`
    relate.value = data.related ?? []
    currentSourceId.value = data.currentSource || data.detail.sources[0]?.id || ''
    currentEpisodeIndex.value = Number(data.currentEpisode) || 0
    // P0-3b（2026-11-10）: URL 带 epid（历史/继续观看写入的集身份）⇒ 先按它在**当前源**里重定位集下标。
    // 同源集序变化（重排/插集/补集）时 data.currentEpisode 已失效，而 epid 仍能对上；
    // 对不上（源已换 / 集已下架 / 老记录无 epid）⇒ 保持原下标 —— 即方案 §3.1.9 的**两级回退**。
    {
      const wantEpid = String(route.query.epid ?? '')
      const srcForEpid = data.detail.sources.find((s) => s.id === currentSourceId.value)
      if (wantEpid && srcForEpid?.episodes?.length) {
        const idx = indexByServerEpid(wantEpid, srcForEpid.episodes.map((e) => e.epid ?? ''))
        if (idx >= 0) currentEpisodeIndex.value = idx
      }
    }
    // 高峰慢源预案: 进播放页后台静默测一轮线路(限并发 2), 结果供「一键切最快」
    // 与卡顿看门狗选目标用; 不自动换源不打扰。每部片只测一次(换集不重测)。
    {
      const key = `${data.detail.mid}:${danmakuEpid.value || `i${currentEpisodeIndex.value}`}`
      if (data.detail.sources.length > 1 && speedTestedKey !== key) {
        speedTestedKey = key
        void testLines(true)
      }
    }
    // 续播进度优先级：URL query.currentTime > history store（严格按 影片::源::集 取该集独立进度）
    let resumeAt = Number(route.query.currentTime) || 0
    if (!resumeAt) {
      const rec = historyStore.getEpisode(id, currentSourceId.value, currentEpisodeIndex.value)
      if (rec && (rec.currentTime ?? 0) > 0) {
        resumeAt = rec.currentTime ?? 0
      }
    }
    applyCurrentEpisodeToPlayer(resumeAt)
    // Web: 保持 loading 直到新源就绪(armSeekOnce→loadedmetadata/canplay)或出错(handleVideoError),
    // 覆盖端侧广告过滤解析窗口 —— 此前这里提前关 loading, 过滤期间(可达数秒)点击视频无任何反馈。
    if (!currentEpisode.value) loading.value = false
  } catch {
    // http 拦截器已 toast，这里只设页面态
    loadError.value = '播放信息加载失败'
    loading.value = false
  }
}

import { telemetry } from '@/utils/telemetry'
import {
  adFilterBadgeText,
  firstChildPlaylistUrl,
  loadingHintText,
  type AdFilterBadgeKind
} from '@/utils/adFilter'
import { rewriteM3u8 } from '@/utils/m3u8Filter'

/** 跳片头片尾按 filmId 持久化, 没存过用默认 90/60 */
const skipSettings = useSkipSettings()
/** 实际生效的跳过秒数: 总开关关闭 → 0/0(不跳), 配置里的秒数原样保留 */
function currentSkipConfig(): { intro: number; outro: number } {
  const id = detail.value?.mid
  if (id === undefined || id === null) {
    return { intro: skipSettings.DEFAULT_INTRO, outro: skipSettings.DEFAULT_OUTRO }
  }
  // 按分类决定默认是否跳（剧集默认开，电影/综艺/动漫默认关）
  return skipSettings.effectiveFor(id, detail.value?.cName ?? '')
}

/** 防止 timeupdate 每秒多次触发 playNext, 用 sourceId/episodeIndex 联合键去抖 */
const outroTriggeredKey = ref('')
/** 片尾跳过前 10s 预告去抖(每集只提示一次) */
const outroPromptKey = ref('')

/* ============ 跳过片头片尾（2026-11-06：由「更多」面板弹窗迁入播放器设置浮窗，3 行）============
 * 行结构：开关 / 片头时长(s) / 片尾时长(s)。时长两行 2026-11-06 由 selector 改成
 * 「[−] 数字 [＋]」数字输入框（只收非负整数，左右按钮各 ±10s）—— artplayer 没有数字输入这种
 * 控件类型，故在行的 mounted 里自行往 .art-setting-item-right 注入，见 mountSkipNumControl。
 * 开关关闭时长两行隐藏（artplayer 无原生条件显隐 → 在行的 mounted 里拿到 $item 后自行 display 控制；
 * 面板高度另由 CSS `.art-settings{height:auto!important}` 收掉，否则会留两行空白）。
 * 值仍按影片持久化（useSkipSettings.save），写回后即时生效（applySkipLive）。 */

/** 当前影片的跳过配置（未设置过 → 用户级全局默认 / 内置 90/60） */
function skipCfgOf(): SkipConfig {
  const id = detail.value?.mid
  return id === undefined || id === null
    ? skipSettings.getDefault()
    : skipSettings.getFor(id, detail.value?.cName ?? '')
}

/** 写回当前影片配置并即时生效（开关关 → 按 0/0 生效，秒数保留） */
function applySkipCfg(cfg: SkipConfig): void {
  const id = detail.value?.mid
  if (id === undefined || id === null) return
  skipSettings.save(id, cfg)
  applySkipLive(cfg.enabled ? { intro: cfg.intro, outro: cfg.outro } : { intro: 0, outro: 0 })
  syncSkipSettingRows()
}

/** 时长两行的 DOM 句柄（行的 mounted 里拿到，用于"开关关则隐藏"） */
let skipIntroRowEl: HTMLElement | null = null
let skipOutroRowEl: HTMLElement | null = null
/** 时长两行的输入框句柄（换片/播放器就绪时把值刷成当前影片配置） */
let skipIntroInputEl: HTMLInputElement | null = null
let skipOutroInputEl: HTMLInputElement | null = null
function syncSkipSettingRows(): void {
  const on = skipCfgOf().enabled
  for (const el of [skipIntroRowEl, skipOutroRowEl]) {
    if (el) el.style.display = on ? '' : 'none'
  }
}

/**
 * 把「片头/片尾时长」行右侧渲染成「[−] 数字 [＋]」控件（2026-11-06 用户要求）：
 *  - artplayer 的 settings 行没有「数字输入」这种右侧控件类型 → 在行的 mounted 里自行注入到 `.art-setting-item-right`；
 *  - 行本身是「button」类型（见 settings 里两项的 icon/onClick 注释），图标与点击行为都归我们；
 *  - 输入只收非负整数（键入时过滤非数字；失焦/回车/点加减时经 normalizeSkipSec 钳到 ≥0）；
 *  - 左右按钮每点一次 ±10s。
 */
function mountSkipNumControl(row: HTMLElement, field: 'intro' | 'outro'): void {
  const right = row.querySelector<HTMLElement>('.art-setting-item-right')
  if (!right || right.dataset.jcSkipNum === '1') return
  right.dataset.jcSkipNum = '1'
  right.classList.add('jc-skip-num')
  right.innerHTML =
    '<button type="button" class="jc-skip-num__btn" data-step="-10" aria-label="减少 10 秒">−</button>' +
    '<input class="jc-skip-num__input" type="text" inputmode="numeric" autocomplete="off" maxlength="5" aria-label="秒数" />' +
    '<button type="button" class="jc-skip-num__btn" data-step="10" aria-label="增加 10 秒">＋</button>'
  const input = right.querySelector<HTMLInputElement>('.jc-skip-num__input')
  if (!input) return
  // 输入框内容始终是「纯数字串」（下面的 input 事件已过滤非数字），故先取数字再交给纯函数钳制
  const read = (): number => normalizeSkipSec(Number(input.value))
  const commit = (n: number): void => {
    const v = normalizeSkipSec(n)
    input.value = String(v)
    const cfg = skipCfgOf()
    // 值没变 → 不重复写库/发请求（change 与 blur 会连着触发两次）
    if (cfg[field] === v) return
    applySkipCfg(field === 'intro' ? { ...cfg, intro: v } : { ...cfg, outro: v })
  }
  input.value = String(normalizeSkipSec(skipCfgOf()[field]))
  // 行本身带点击行为 → 控件内的指针事件就地拦掉，不冒泡给行
  for (const ev of ['click', 'pointerdown', 'mousedown', 'touchstart']) {
    right.addEventListener(ev, (e) => e.stopPropagation())
  }
  right.querySelector('[data-step="-10"]')?.addEventListener('click', () => commit(read() - 10))
  right.querySelector('[data-step="10"]')?.addEventListener('click', () => commit(read() + 10))
  // 键入即过滤：只留数字（非负整数）
  input.addEventListener('input', () => {
    const digits = input.value.replace(/[^\d]/g, '').slice(0, 5)
    if (input.value !== digits) input.value = digits
  })
  input.addEventListener('change', () => commit(read()))
  input.addEventListener('blur', () => commit(read()))
  input.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') input.blur()
  })
  if (field === 'intro') skipIntroInputEl = input
  else skipOutroInputEl = input
}

/** 播放器就绪 / 换片后：把三行的状态同步成「当前影片的真实配置」
 *  （时长两行不再走 setting.update —— 那样会换掉行元素、把注入的数字控件冲掉；直接刷输入框的值更稳） */
function syncSkipSettingsUI(): void {
  const p = player.value
  if (!p) return
  const cfg = skipCfgOf()
  p.setting?.update({
    name: 'jc-skip-switch',
    html: '跳过片头片尾',
    switch: cfg.enabled,
    tooltip: cfg.enabled ? '已开启' : '已关闭'
  })
  // 正在输入时不覆盖用户正在敲的值
  if (skipIntroInputEl && document.activeElement !== skipIntroInputEl) {
    skipIntroInputEl.value = String(cfg.intro)
  }
  if (skipOutroInputEl && document.activeElement !== skipOutroInputEl) {
    skipOutroInputEl.value = String(cfg.outro)
  }
  syncSkipSettingRows()
}

/** 播放器就绪 & 换片时同步跳过设置行（player 为 shallowRef，init 后才有值） */
watch([player, () => detail.value?.mid], ([p]) => {
  if (p) nextTick(syncSkipSettingsUI)
})

/**
 * 改跳过设置后立即按新 intro/outro 生效。
 *  - 片尾: 重置去抖 key, 让新 outro 阈值在下次 timeupdate 立即重新判定(onPlayerTimeUpdateForSkipOutro 每帧读最新配置)。
 *  - 片头: 仅当"还在片头区"(当前进度 < 新 intro 且 < 旧+缓冲, 即用户刚进/刚改没主动拖到正片)才前跳, 避免把正在看正片的用户硬拽走。
 */
function applySkipLive(cfg: { intro: number; outro: number }): void {
  const p = player.value
  if (!playerReady.value || !p) return
  // 片尾: 清去抖, 新阈值立即重新判定
  outroTriggeredKey.value = ''
  outroPromptKey.value = ''
  // 片头: 只在"仍处片头区"且新片头更靠后时前跳
  try {
    const duration = p.duration || 0
    const current = p.currentTime || 0
    const INTRO_LIVE_WINDOW = 180 // 当前进度在前 3 分钟内才视为"还在片头区", 可即时前跳
    if (
      cfg.intro > 0 &&
      duration > 300 &&
      current < cfg.intro &&
      current < INTRO_LIVE_WINDOW &&
      cfg.intro < duration
    ) {
      p.currentTime = cfg.intro
      toast('info', `已跳过片头 ${cfg.intro}s`)
    }
  } catch {
    /* ignore */
  }
}

/**
 * 把当前 episode 的 link 写入播放器 src ref（player composable 会响应式切换）。
 * @param resumeAt  续播秒数(该集自身进度; 0=从头/跳片头)
 * @param autoPlay  新片源就绪后是否自动续播。仅当"切集前在播放"才传 true,
 *                  避免用户已暂停时静默自动播放。初始进入播放页用 false。
 */
function applyCurrentEpisodeToPlayer(resumeAt = 0, autoPlay = false): void {
  const ep = currentEpisode.value
  if (!ep) return
  outroTriggeredKey.value = '' // 切集重置跳片尾去抖
  outroPromptKey.value = '' // 切集重置片尾预告
  // 广告过滤成功提示: 由 watch(currentSrc)→resolvePlaySrc 端侧过滤拿响应头 X-Ad-Filtered 直接提示
  // (不再查 /m3u8/stats, server 抓不到 bf 源)
  const skip = currentSkipConfig()
  // 切集/切源立即复位(用户要求 2026-10-18): 先作废上一集在途的过滤/加载(abort 全部
  // 在途 fetch + 作废竞态令牌), 界面立刻切到"新集准备中" —— 不再停留在旧集状态等旧请求跑完。
  cancelPendingResolve()
  prefetchAbort?.abort() // 在途的下一集预取一并取消
  prefetchedEpisodeKey.value = '' // 允许新目标集重新预取
  adFilterBadge.value = null // 清掉上一集的过滤结果角标, 新集过滤完成后回填
  currentSrc.value = ep.link
  // 续播目标: 该集自身进度 > 跳片头; 短视频/无记录=0。记录到 pending*, 供新源就绪后 armSeekOnce 使用。
  const seekTo = resumeAt > 0 ? resumeAt : skip.intro
  pendingResumeAt = seekTo
  pendingAutoPlay = autoPlay
  // 旧片源立即回到初始状态: pause + reset(卸掉旧源、清画面与进度), 新源就绪前只露 loading 层;
  // reset 若在个别实现上抛错, 退回仅 pause(旧画面仍会被 loading 遮罩盖住)。
  const pOld = player.value
  if (pOld && playerReady.value) {
    try {
      pOld.pause()
      pOld.reset()
    } catch {
      try {
        pOld.pause()
      } catch {
        // ignore
      }
    }
  }
  // 标记等待新源: playSrc 实际变化(watch(playSrc))后再 arming 一次, 确保监听挂在新源加载之前,
  // 解决"复用播放器切 HLS 源个别内核不重发 loadedmetadata"导致卡在暂停态 0 的问题。
  awaitingNewSource = true
  playSrcReady.value = false // 新片源未就绪, 遮罩文案回到"正在准备视频"
  // 切集/切源立即进入 loading 态: 文案 loadingHint 按过滤开关/取源方式给出"广告过滤中/正在准备视频"。
  loading.value = true
}

/* ============ 下一集预取(自动连播场景, 消除切集过滤窗口) ============
 * 仅当"广告过滤开 + 自动连播开启 + 有下一集 + 距自动切集点 <= 60s"才后台预取(幂等+静默失败):
 *   - 端侧取源(client, 默认): 把下一集"抓源+过滤"整个提前跑掉, 过滤文本存本地缓存
 *     (filteredTextCache) → 自动切集时 resolvePlaySrc 缓存命中, 过滤窗口归零。
 * 切集时在途预取立即 abort。 */
const prefetchedEpisodeKey = ref('')
let prefetchAbort: AbortController | null = null
async function prefetchNextEpisode(): Promise<void> {
  if (!adFilter.value || !autoPlayNext.value || !hasNext.value) return
  if (!hasHlsEngine) return // 无 HLS.js 能力设备: 无端侧过滤形态, 无可预热
  const nextIdx = currentEpisodeIndex.value + 1
  const key = `${currentSourceId.value}/${nextIdx}`
  if (prefetchedEpisodeKey.value === key) return
  prefetchedEpisodeKey.value = key
  try {
    // 集表已在内存(detail.sources 含全部源完整集表) —— 直接读, 空才回源
    // (旧实现每集多打一次全量 PlayInfo, 片尾 60s 窗口与切集竞争)
    let ep = currentSource.value?.episodes?.[nextIdx]
    if (!ep) {
      const data: PlayInfo = await filmApi.getPlayInfo({
        mid: String(route.query.id ?? ''),
        source: currentSourceId.value,
        episode: nextIdx
      })
      ep = data?.detail?.sources
        ?.find((s) => s.id === currentSourceId.value)
        ?.episodes?.[nextIdx]
    }
    if (!ep || !reM3u8.test(ep.link)) return
    // 挂 signal: 切集/切源时立即取消在途预取。
    prefetchAbort?.abort()
    const ctl = new AbortController()
    prefetchAbort = ctl
    // 端侧取源(需 MSE): 提前跑完整过滤链(master 免过滤), 过滤文本入本地缓存。
    const r = await filterPlaylistChain(ep.link, ctl.signal)
    rememberFilteredText(ep.link, r.text, r.filtered)
  } catch {
    /* 预取失败不影响播放(切集时再付一次全价); abort 走这里被静默吞掉 */
  }
}

/** Web 播放器 timeupdate 监听: 接近片尾自动播下一集 (key 去抖) */
function onPlayerTimeUpdateForSkipOutro(): void {
  const p = player.value
  if (!p) return
  const skip = currentSkipConfig()
  // 自动连播关闭 → 不自动跳片尾(跳过片尾=进下一集, 属连播范畴); 跳片头不受影响
  if (!autoPlayNext.value) return
  if (skip.outro <= 0 || !hasNext.value) return
  const duration = p.duration || 0
  const current = p.currentTime || 0
  if (duration <= 300 || current <= 0) return
  const remaining = duration - current
  // 预取下一集: 距自动切集点 <=60s 时后台预热服务器过滤缓存(幂等, 静默, 失败不影响播放)
  if (remaining <= skip.outro + NEXT_EP_PREFETCH_LEAD_S) {
    prefetchNextEpisode()
  }
  const key = `${currentSourceId.value}/${currentEpisodeIndex.value}`
  // 跳过片尾前 10s 预告(每集一次)
  if (remaining <= skip.outro + 10 && remaining > skip.outro) {
    if (outroPromptKey.value !== key) {
      outroPromptKey.value = key
      toast('info', '10 秒后自动跳过片尾, 播放下一集')
    }
    return
  }
  if (remaining > skip.outro) return
  if (outroTriggeredKey.value === key) return
  outroTriggeredKey.value = key
  // 片尾自动跳 = 用户正在看，必须显式传 autoPlay=true。
  // 不能依赖 playNextAuto() 的默认值——它会落到 selectEpisode 的 wasPlaying 推断，
  // 而片尾时刻视频状态已不是「播放中」，推断为 false 就会跳集后停在暂停（表现为到片尾不连播）。
  playNextAuto(true)
}

/** ---------- 触屏手势(web 专用; TV/原生播放器不适用) ---------- */
const isPlayerFullscreen = ref(false)

/** 网页全屏标志(方案 §C7): 与 isPlayerFullscreen 分离 —— 后者还驱动触屏手势启用(语义=真全屏),
 *  网页全屏(桌面 fullscreenWeb)只参与选集触发条件, 混入会误启手势。值在 onMounted 里与
 *  真全屏一起由 fullscreenchange/fullscreenwebchange 双事件重读同步。 */
const isPlayerFullscreenWeb = ref(false)
/** §C7 全屏选集面板开关: 控制条「选集」按钮唤出, Esc/面板内切集换源收起 */
/** 「选集」按钮是否有意义（用户 2026-11-06 要求：整片只有一集则不显示选集按钮）。
 *  多源时保留 —— 面板同时承担「切源」，此时仍有可选内容。 */
const hasEpisodeChoice = computed(() => {
  const srcs = detail.value?.sources ?? []
  if (srcs.length > 1) return true
  return (srcs[0]?.episodes?.length ?? 0) > 1
})

const episodePickerOpen = ref(false)
/** 选集触发条件: 真全屏或网页全屏(补此前只翻 fullscreen 的缺口) */
const episodePickerAvailable = computed(
  () => isPlayerFullscreen.value || isPlayerFullscreenWeb.value
)
watch(episodePickerAvailable, (v) => {
  // 退出全屏(真/网页)瞬间收起面板: 触发条件失效, 面板无处安放
  if (!v) episodePickerOpen.value = false
})

/** loading 遮罩文案(三档纯函数 loadingHintText, 逐档单测覆盖):
 *  未就绪+过滤在途「正在准备视频 · 广告过滤中…」/ 未就绪「正在准备视频…」/
 *  片源已就绪等播放器「正在缓冲视频…」—— 过滤落地到 canplay 之间文案必须反映真实阶段。 */
const loadingHint = computed(() =>
  loadingHintText({
    srcReady: playSrcReady.value,
    filtering: !!(currentEpisode.value && adFilter.value && reM3u8.test(currentEpisode.value.link))
  })
)

/** loading 遮罩兜底: 超过 25s 仍未就绪(极端慢网 / 就绪事件丢失)则撤遮罩 + 提示,
 *  防无限阻塞(正常路径 2~8s; 撤后用户仍可见视频区与控制条, 可手动切源重试)。 */
const LOADING_FALLBACK_MS = 25_000
let loadingFallbackTimer: number | undefined
watch(loading, (v) => {
  if (loadingFallbackTimer !== undefined) {
    window.clearTimeout(loadingFallbackTimer)
    loadingFallbackTimer = undefined
  }
  if (!v) return
  loadingFallbackTimer = window.setTimeout(() => {
    loadingFallbackTimer = undefined
    if (!loading.value) return
    loading.value = false
    // 25s 未就绪上报(区分"正在缓冲"卡死: playSrc 已就绪但 playing 不来 = 视频数据层卡住)
    telemetry.track('error', {
      category: 'video-loading-fallback',
      action: playSrcReady.value ? 'src-ready-stuck' : 'src-not-ready',
      label: currentSrc.value.slice(0, 160),
      value: LOADING_FALLBACK_MS,
      extra: {
        sourceId: currentSourceId.value,
        episodeIndex: currentEpisodeIndex.value,
        filmId: detail.value ? String(detail.value.mid) : undefined
      }
    })
    toast('info', '视频加载较慢, 可尝试切换播放源')
  }, LOADING_FALLBACK_MS)
})

/** loading 阻塞期禁用播放器手势(双击全屏/长按倍速/滑动 seek) */
/** A6-19: 影片没有任何可播源(检测源全空) → 显式空态而非黑播放器卡 25s 兜底 */
const noPlayableSources = computed(
  () => !!detail.value && (!detail.value.sources || detail.value.sources.length === 0)
)
const gesturesEnabled = computed(() => !loading.value)
/** 移动端 extra timeout: mobile/hls.js blob URL 在 loading 持续 10s 后强制撤遮罩,
 *  作为 video:playing 事件补充兜底(极端情况下 playing 延迟过久, 避免用户无限等待)。
 *  与 25s LOADING_FALLBACK_MS 配合: 先触发的生效, 互不干扰。 */
let mobileExtraTimeout: number | undefined
watch(loading, (v) => {
  if (mobileExtraTimeout !== undefined) {
    window.clearTimeout(mobileExtraTimeout)
    mobileExtraTimeout = undefined
  }
  if (!v || !isMobile.value) return
  mobileExtraTimeout = window.setTimeout(() => {
    mobileExtraTimeout = undefined
    if (!loading.value) return
    loading.value = false
    telemetry.track('action', {
      category: 'video-loading-mobile-extra',
      action: 'fallback-clear',
      label: currentSrc.value.slice(0, 160)
    })
  }, 10_000)
})
/** 控制条可见状态(usePlayer 由 ArtPlayer 'control' 事件派生的 useractive/userinactive 驱动)。
 * 全屏左上角标题层跟随它显隐; 暂停时 ArtPlayer 控制条常显 → 用 paused 兜底强制显示。 */
const playerControlsVisible = ref(true)
/** 覆盖层宿主: 全屏元素是 ArtPlayer 的 .art-video-player 容器, 广告角标/手势提示若留在
 * 外层 wrap(其兄弟节点), 全屏时会随 DOM 落在全屏元素之外而全部不可见。player 初始化后
 * 把宿主指向 art 的根节点, Teleport 即把覆盖层迁进去。 */
const playerOverlayHost = ref<HTMLElement | null>(null)
const {
  onTouchStart: onPlayerTouchStart,
  onTouchMove: onPlayerTouchMove,
  onTouchEnd: onPlayerTouchEnd,
  gestureRateHint,
  gestureSeekHint
} = usePlayerGestures({
  player,
  paused,
  buffering,
  fullscreen: isPlayerFullscreen,
  enterTempRate,
  exitTempRate,
  // loading 阻塞期禁用手势: 遮罩拦得住鼠标, 但 wrapper 上的 touch 事件仍会触发(双击误进全屏)
  enabled: gesturesEnabled
})

/** ---------- 集数 / 源切换 ---------- */
/**
 * 切源（手动 / 自动共用）。集对齐见 `utils/episodeEpid`（方案：方案-epid集身份与跨源对齐）——
 * 以前是"保同下标"，对剧/动漫等价，但**综艺各源分集不一致时会切到错集**。
 * `opts.auto`：
 *   · 'strict' —— 看门狗换源（慢，可以不切）：**只放行精确档**，兜底档不切（宁可不切不乱切）；
 *   · 'loose'  —— error 轮换（已经播不了，必须试）：放行所有档，兜底档给出提示；
 *   · 不传      —— 用户手动切源：放行所有档，兜底档给出提示。
 * 返回是否真的切了（调用方据此决定提示文案）。
 */
function changeSource(sourceId: string, opts?: { auto?: 'strict' | 'loose' }): boolean {
  if (!detail.value) return false
  const next = detail.value.sources.find((s) => s.id === sourceId)
  if (!next) return false
  // 空集数源(采集解析失败的行, 服务端聚合不过滤): selectEpisode 会静默 return,
  // 这里必须如实返回 false —— 否则看门狗弹"已切换"实际原地不动、error 路径
  // 停在"正在尝试切换…"没有下文(评审 Low)。
  if (!next.episodes.length) return false
  const curSrc = detail.value.sources.find((s) => s.id === currentSourceId.value)
  const curEps = (curSrc?.episodes ?? []).map((e) => e.episode ?? '')
  const tgtEps = next.episodes.map((e) => e.episode ?? '')
  const align = alignEpisode(currentEpisodeIndex.value, curEps, tgtEps)
  // 自动换源只认精确档：兜底档是启发式，乱切比不切更糟
  if (opts?.auto === 'strict' && !canAutoSwitch(align.tier)) {
    telemetry.track('action', {
      category: 'source-switch',
      action: 'align-blocked',
      label: sourceId,
      value: 0,
      extra: { tier: align.tier, curIndex: currentEpisodeIndex.value, curEp: curEps[currentEpisodeIndex.value] ?? '' }
    })
    return false
  }
  const keepEp =
    align.index >= 0
      ? align.index
      : Math.max(0, Math.min(currentEpisodeIndex.value, next.episodes.length - 1))
  if (align.tier === 'byOrdinal' || align.tier === 'position') {
    toast('info', `该线路分集不同，已按顺序对应到第 ${keepEp + 1} 集`)
  }
  // 续播: 优先该(源,集)已记录进度; 无记录则沿用当前播放头, 让用户从原位置继续
  const epRec = historyStore.getEpisode(String(detail.value.mid), sourceId, keepEp)
  const resumeAt = epRec?.currentTime ?? Math.floor(playerCurrentTime.value || 0)
  telemetry.track('action', {
    category: 'source-switch',
    action: align.tier,
    label: sourceId,
    value: keepEp,
    extra: { auto: opts?.auto ?? 'manual', curIndex: currentEpisodeIndex.value, tier: align.tier }
  })
  selectEpisode({ sourceId, episodeIndex: keepEp, resumeAt })
  return true
}

function selectEpisode(payload: { sourceId: string; episodeIndex: number; resumeAt?: number; autoPlay?: boolean }): void {
  if (!detail.value) return
  const src = detail.value.sources.find((s) => s.id === payload.sourceId)
  if (!src) return
  const ep = src.episodes[payload.episodeIndex]
  if (!ep) return
  // 同 (源,集) 重复选择: 不重走切集流程 —— 否则 currentSrc 不变 → playSrc 不变 →
  // watch(playSrc) 不触发 → armSeekOnce 不执行 → switchInFlight 互斥窗口悬挂, 自动连播被永久卡死。
  if (payload.sourceId === currentSourceId.value && payload.episodeIndex === currentEpisodeIndex.value) {
    return
  }

  // 用户切换源/集, 视为新的尝试, 重置错误重试计数
  resetRetry()
  // 卡顿升级状态随切集/切源归零（新源重新攒卡顿计数；并行缓存若在生效一并退出）
  resetStallEscalation()
  // 切集互斥: 从这里开始到新片源就绪前, 忽略一切自动切集(见 switchInFlight 注释)。
  // 手动切集总是放行(重新进入互斥窗口), 仅自动入口在窗口内被 playNextAuto 拦截。
  switchInFlight = true
  // 切换前先把当前进度写历史
  flushHistory()

  // 续播: 优先用调用方显式传入的 resumeAt(切源保留当前位置); 否则取该集独立进度(切集回到上次中断处)
  const id = String(detail.value.mid)
  const epRec = historyStore.getEpisode(id, payload.sourceId, payload.episodeIndex)
  const resumeAt = payload.resumeAt ?? (epRec?.currentTime ?? 0)
  if (import.meta.env.DEV) {
    console.debug('[PlayView][selectEpisode]', {
      payload,
      episodeMapHit: epRec ?? null,
      resumeAt,
      pausedBefore: !paused.value
    })
  }
  // 切集后是否自动续播: 默认"切集前在播放"才续播(用户已暂停则不静默自动播放); 显式 autoPlay 覆盖
  const wasPlaying = !paused.value
  const autoPlay = payload.autoPlay ?? wasPlaying

  currentSourceId.value = payload.sourceId
  currentEpisodeIndex.value = payload.episodeIndex
  applyCurrentEpisodeToPlayer(resumeAt, autoPlay)

  // 同步 router query（不刷新页面，仅替换 URL，保证刷新后能恢复）
  void router.replace({
    path: '/play',
    query: {
      id: String(detail.value.mid),
      source: payload.sourceId,
      episode: String(payload.episodeIndex)
    }
  })
}

/** 清理指定集的播放记忆(封装 filmId 空值判断)。本集自然播完/自动切集时调用,
 * 防止"倒数 5 分钟不上报进度"导致的旧进度滞留。 */
function clearEpisodeMemory(filmId: number | string | undefined | null, srcId: string, epIdx: number): void {
  if (filmId === undefined || filmId === null || filmId === '') return
  void historyStore.clearEpisode(String(filmId), srcId, epIdx)
}

/** 自动连播入口(ended / 片尾 timeupdate): 切集互斥窗口内忽略 —— 修"连跳 2 集"。
 * 两道防线: ①互斥窗口 = selectEpisode 落地 → 新片源就绪(armSeekOnce 生效), 窗口内旧视频
 * 残余 timeupdate/ended 会以"新集"身份再次通过去抖, 不拦截就会再跳一集, 且把旧播放头写进
 * 中间集的历史(进度串集); ②就绪后 10s 冷却, 防个别源就绪后仍迟到触发残余事件。
 * 手动切集按钮不受任何一道限制。 */
function playNextAuto(forceAutoPlay = false): void {
  if (switchInFlight) return
  if (Date.now() < autoNextGuardUntil) return
  if (!hasNext.value) return
  // 自动切集 = 本集已播完: 先记下本集(源,集)再切(切完 current* 已指向新集), 随后清其记忆
  const filmId = detail.value?.mid
  const srcId = currentSourceId.value
  const epIdx = currentEpisodeIndex.value
  playNext(forceAutoPlay)
  clearEpisodeMemory(filmId, srcId, epIdx)
}

function playNext(autoPlay?: boolean): void {
  if (!hasNext.value) return
  selectEpisode({
    sourceId: currentSourceId.value,
    episodeIndex: currentEpisodeIndex.value + 1,
    autoPlay
  })
}

function playPrev(): void {
  if (!hasPrev.value) return
  selectEpisode({
    sourceId: currentSourceId.value,
    episodeIndex: currentEpisodeIndex.value - 1
  })
}

/** ---------- §C7 全屏选集面板 ---------- */
function openEpisodePicker(): void {
  // 与播放器自带设置浮窗(.art-settings)同款交互: 再点同一次按钮即收起(toggle)。
  // (原实现只有"打开", 面板上另挂关闭钮 —— 2026-11-06 重做时随标题栏一并去掉)
  if (episodePickerOpen.value) {
    closeEpisodePicker()
    return
  }
  // 齿轮设置面板(.art-settings z=90)高于本面板(z=65), 且本面板 @click.stop 不触发 ArtPlayer
  // 点外关闭 → 若设置面板已开, 两面板会同屏叠放(第2轮评审 C7-4); 打开选集面板前先收掉它
  const p = player.value
  if (p && p.setting.show) p.setting.show = false
  episodePickerOpen.value = true
}

function closeEpisodePicker(): void {
  episodePickerOpen.value = false
}

/**
 * 点面板外任意处自动关闭 —— 与播放器自带设置浮窗同款交互（2026-11-06 用户要求）。
 * 用捕获阶段监听；**只排除「选集」按钮自己**（靠 usePlayer 打的 data-jc-episode-picker 标记）：
 *   · 点控制条其它按钮（播放/音量/全屏/设置…）→ 关面板 ✓ 与"点视频关闭"一致；
 *   · 点「选集」按钮本身 → 交给按钮的 toggle 开合 ✓
 *     （若把整条控制栏都排除，就会变成"点控制条不关、点视频才关"的不一致行为）
 */
function onDocPointerDown(e: PointerEvent): void {
  if (!episodePickerOpen.value) return
  const t = e.target as HTMLElement | null
  if (!t || t.closest('.jc-fs-picker') || t.closest('[data-jc-episode-picker]')) return
  closeEpisodePicker()
}
onMounted(() => document.addEventListener('pointerdown', onDocPointerDown, true))
onScopeDispose(() => document.removeEventListener('pointerdown', onDocPointerDown, true))

/** 面板内选集/换源: 复用页面级 selectEpisode / changeSource —— 数据流零新增, 弹幕/过滤/进度
 *  自动接管(方案 §C7); 操作后收面板。同源点击在 EpisodeTabs.selectSource 已 guard(不 emit);
 *  同集点击 selectEpisode 内部幂等, 收面板即用户意图。 */
function handlePickerSelect(payload: { sourceId: string; episodeIndex: number }): void {
  selectEpisode(payload)
  closeEpisodePicker()
}

function handlePickerChangeSource(sourceId: string): void {
  changeSource(sourceId)
  closeEpisodePicker()
}

/** ---------- 键盘 / D-pad ---------- */
/** 回车切换全屏/非全屏(桌面语义, 与触摸双击一致) */
function togglePlayerFullscreen(): void {
  const p = player.value
  if (!p) return
  try {
    p.fullscreen = !p.fullscreen
  } catch {
    /* ignore */
  }
}

/** 桌面/移动: 键盘始终控制播放器, 与焦点无关 —— 点击按钮留下的焦点不再接管按键。
 * 左右=进度 ±10s, 空格=暂停/继续, 回车=全屏切换, 上下=音量, Esc=返回。
 * 全屏与非全屏行为一致(window 级监听)。 */
/**
 * ArtPlayer **内部** DOM 选择器 —— 非公开契约（types 里只有 currentTime/seek）。
 * 集中一处，便于升级时一次性修正；启动自检取不到会自动降级到自绘浮标。
 */
const ART_DOM = {
  played: '.art-progress-played',
  indicator: '.art-progress-indicator',
  tip: '.art-progress-tip'
} as const

/** 自检失败标记：true ⇒ 不再尝试复用原生浮标，直接走自绘 */
let artDomDegraded = false

function selfCheckArtDom(): void {
  const host = (player.value?.template?.$player as HTMLElement | undefined) ?? undefined
  if (!host) return
  const missing = (Object.keys(ART_DOM) as (keyof typeof ART_DOM)[]).filter(
    (k) => !host.querySelector(ART_DOM[k])
  )
  // 幂等：player 重建后若结构恢复正常，允许复位降级标记（否则一次降级就永久降级）
  artDomDegraded = missing.length > 0
  if (!artDomDegraded) return
  // 只在启动时报一次：让"升级导致失效"显性可见，而不是等用户反馈
  console.warn(
    '[PlayView] ArtPlayer 内部选择器缺失，长按预览将退回自绘浮标：',
    missing.map((k) => `${k}=${ART_DOM[k]}`),
    '（多半是 artplayer 升级改了内部结构）'
  )
}

/** 长按方向键 = B 方案：长按期间**只累计预览位移**，松手才真正 seek 一次。
 *  原因：`video.currentTime = x` 会进入 seeking 状态，浏览器在 seeking 期间**不派发 timeupdate**，
 *  而进度条由 timeupdate 驱动 ⇒ 长按中进度条冻住、松手才跳。预览式全程不进入 seeking。 */
const SEEK_STEP_S = 10
let seekPreviewActive = false
let seekPreviewBase = 0
let seekPreviewDelta = 0

/** 长按期间把预览位置直接画到进度条上（played 宽度 + indicator 位置）。
 *  为什么不改 currentTime：那会进入 seeking，浏览器在 seeking 期间不发 timeupdate，
 *  ArtPlayer 的进度条由 timeupdate 驱动 —— 这正是"长按进度条不动"的根因。
 *  这里用 rAF 逐帧覆盖，压过约 4Hz 的 timeupdate。 */
let seekPreviewRaf = 0

function paintSeekPreview(): void {
  const p = player.value
  const dur = p?.duration || 0
  if (!p || dur <= 0) return
  const host = p.template?.$player as HTMLElement | undefined
  if (!host) return
  const target = Math.min(Math.max(0, seekPreviewBase + seekPreviewDelta), dur)
  const pct = (target / dur) * 100
  const bar = host.querySelector(ART_DOM.played) as HTMLElement | null
  const dot = host.querySelector(ART_DOM.indicator) as HTMLElement | null
  if (bar) bar.style.width = pct + '%'
  if (dot) dot.style.left = pct + '%'
  showSeekMarker(host, pct, target)
}

/**
 * 长按预览浮标：**优先复用 ArtPlayer 原生的 .art-progress-tip**（拖拽进度条时本来就会显示的那个），
 * 这样位置口径/样式与原生完全一致；只有在拿不到原生元素时才退回自绘 .jc-seek-marker。
 * 长按时没有鼠标 hover，原生 tip 默认不可见，故显式抬到可见；松手时撤掉内联覆盖交还原生控制。
 */
function fmtTimeShort(sec: number): string {
  const mm = Math.floor(sec / 60)
  const ss = Math.floor(sec % 60)
  return `${mm}:${String(ss).padStart(2, '0')}`
}

function nativeProgressTip(host: HTMLElement): HTMLElement | null {
  // 自检失败 ⇒ 明确降级，连"碰巧还能取到"也不再用，避免两套外观混用
  if (artDomDegraded) return null
  return host.querySelector(ART_DOM.tip) as HTMLElement | null
}

function showSeekMarker(host: HTMLElement, pct: number, target: number): void {
  const tip = nativeProgressTip(host)
  if (tip) {
    tip.textContent = fmtTimeShort(target)
    tip.style.left = pct + '%'
    tip.style.opacity = '1'
    tip.style.visibility = 'visible'
    // 原生 tip 默认 transform: scale(0.5)，只有祖先带 .art-progress-hover 时才放大到 1；
    // 长按没有 hover，故必须内联 scale(1)，否则浮标只有一半大小。
    // 另外：原生居中是在 JS 里靠"left 减去半个浮标宽度"做的（CSS 无 translateX(-50%)），
    // 我们直接给 left=pct% 会让浮标右偏半宽 ⇒ 这里补 translateX(-50%) 与圆点对齐。
    tip.style.transform = 'translateX(-50%) scale(1)'
    return
  }
  let el = host.querySelector('.jc-seek-marker') as HTMLElement | null
  if (!el) {
    el = document.createElement('div')
    el.className = 'jc-seek-marker'
    host.appendChild(el)
  }
  el.textContent = fmtTimeShort(target)
  el.style.left = pct + '%'
  el.style.display = 'block'
}

function hideSeekMarker(): void {
  const host = player.value?.template?.$player as HTMLElement | undefined
  if (!host) return
  const tip = nativeProgressTip(host)
  if (tip) {
    // 先禁过渡再撤内联：否则 css transition 会让浮标"在 left 已跳回 0 的状态下渐隐"
    // ⇒ 用户看到它闪现到进度条最左再消失。
    tip.style.transition = 'none'
    tip.style.removeProperty('opacity')
    tip.style.removeProperty('visibility')
    tip.style.removeProperty('transform')
    // left 必须还原：否则残留位置会盖住下一次原生 hover 的定位
    tip.style.removeProperty('left')
    // 强制回流让上面的撤销立即生效，然后恢复过渡，把控制权完全交还原生
    void tip.offsetWidth
    tip.style.removeProperty('transition')
  }
  const el = host.querySelector('.jc-seek-marker') as HTMLElement | null
  if (el) el.style.display = 'none'
}

function stopSeekPreviewPaint(): void {
  if (seekPreviewRaf) {
    cancelAnimationFrame(seekPreviewRaf)
    seekPreviewRaf = 0
  }
}

function startSeekPreviewPaint(): void {
  stopSeekPreviewPaint()
  const tick = (): void => {
    if (!seekPreviewActive) {
      seekPreviewRaf = 0
      return
    }
    paintSeekPreview()
    seekPreviewRaf = requestAnimationFrame(tick)
  }
  seekPreviewRaf = requestAnimationFrame(tick)
}

function startSeekPreview(dir: -1 | 1): void {
  const p = player.value
  if (!p) return
  if (!seekPreviewActive) {
    seekPreviewActive = true
    seekPreviewBase = p.currentTime || 0
    seekPreviewDelta = 0
  }
  seekPreviewDelta += dir * SEEK_STEP_S
  startSeekPreviewPaint()
}

/** 松手落定：真正 seek 一次（未处于预览态则什么都不做）。 */
function commitSeekPreview(): void {
  if (!seekPreviewActive) return
  const p = player.value
  const delta = seekPreviewDelta
  seekPreviewActive = false
  seekPreviewDelta = 0
  stopSeekPreviewPaint()
  hideSeekMarker()
  if (!p || delta === 0) return
  const dur = p.duration || 0
  const target = Math.min(Math.max(0, seekPreviewBase + delta), dur || 1e9)
  playerSeekBy(target - (p.currentTime || 0))
}

function handleKeyup(e: KeyboardEvent): void {
  if (e.key === 'ArrowLeft' || e.key === 'ArrowRight') commitSeekPreview()
}
function handleDesktopKeydown(e: KeyboardEvent, key: string, target: HTMLElement | null): void {
  const tag = target?.tagName?.toLowerCase()
  const onUiButton = tag === 'button' || tag === 'a'
  // §C7: Esc 优先关选集面板(全屏内最上层浮层, 先于下方弹层分支; 关了面板, 下次 Esc 才走弹层/返回)
  if (key === 'Escape' && episodePickerOpen.value) {
    e.preventDefault()
    closeEpisodePicker()
    return
  }
  // 弹层打开时键盘交给弹层自身: Esc 关弹层而非返回, Enter/空格不劫持(防误切全屏等)
  if (moreActionsOpen.value) {
    if (key === 'Escape') {
      e.preventDefault()
      moreActionsOpen.value = false
    }
    return
  }
  switch (key) {
    case ' ':
    case 'Spacebar':
      // 焦点在选集/工具条等交互区控件上时放行原生激活(P2-13: 全局劫持曾让纯键盘用户
      // 无法操作集列表) —— 仅焦点游离时才接管为播放器快捷键
      if (onUiButton && target?.closest?.('.jc-play-grid__aside, .jc-play-toolbar, .jc-pt-more__panel, .jc-fs-picker')) {
        return
      }
      e.preventDefault()
      if (onUiButton) target?.blur()
      if (paused.value) {
        void playerPlay()
      } else {
        playerPause()
      }
      break
    case 'Enter':
      if (onUiButton && target?.closest?.('.jc-play-grid__aside, .jc-play-toolbar, .jc-pt-more__panel, .jc-fs-picker')) {
        return
      }
      e.preventDefault()
      if (onUiButton) target?.blur()
      togglePlayerFullscreen()
      break
    case 'ArrowLeft':
      e.preventDefault()
      startSeekPreview(-1)
      break
    case 'ArrowRight':
      e.preventDefault()
      startSeekPreview(1)
      break
    case 'ArrowUp': {
      e.preventDefault()
      const cur = player.value?.volume ?? 0.6
      playerSetVolume(Math.min(1, cur + 0.05))
      break
    }
    case 'ArrowDown': {
      e.preventDefault()
      const cur = player.value?.volume ?? 0.6
      playerSetVolume(Math.max(0, cur - 0.05))
      break
    }
    case 'Escape':
      // 返回详情页
      e.preventDefault()
      goBackToDetail()
      break
    default:
      break
  }
}

function handleKeydown(e: KeyboardEvent): void {
  // 输入框聚焦时不拦截
  const target = e.target as HTMLElement | null
  const tag = target?.tagName?.toLowerCase()
  if (tag === 'input' || tag === 'textarea' || target?.isContentEditable) {
    return
  }
  const key = normalizeDpadKey(e)
  handleDesktopKeydown(e, key, target)
}

/** #3: 清理本视频的播放缓存 —— 删除该片全部观看历史(影片级 + 所有源/集的独立进度),
 * 本地与登录态云端同步清。跳过设置/点赞是用户偏好, 不在此列。 */
async function clearFilmCache(): Promise<void> {
  const id = detail.value?.mid
  if (id === undefined || id === null) return
  moreActionsOpen.value = false
  await historyStore.remove(String(id))
  toast('success', '已清理本视频的播放缓存')
}

function goBackToDetail(): void {
  const id = filmId.value
  if (id) {
    void router.push({ path: '/filmDetail', query: { link: id } })
    return
  }
  void router.push('/index')
}

/** ---------- 视频源错误处理 ----------
 * 旧实现见到 error 立刻换源, 但弱网下临时超时也会触发 error,
 * 直接换源用户体验是"莫名其妙跳到下一个源". 现在改:
 *   1. 同 (source, episode) 先原地重试 2 次, 退避 1.5s / 4s
 *   2. 仍失败再换下一个源 (老逻辑)
 *   3. canplay 触发时重置计数, 避免历史错误累积
 */
const MAX_SAME_SOURCE_RETRIES = 2
const RETRY_DELAYS_MS = [1500, 4000]
const retryCount = ref<number>(0)
let retryTimer: number | undefined

function resetRetry(): void {
  retryCount.value = 0
  if (retryTimer !== undefined) {
    window.clearTimeout(retryTimer)
    retryTimer = undefined
  }
  fallbackRounds = 0
  resetStallWatchdog() // 新集/成功恢复播放: 卡顿看门狗状态一并归零
}

/* ============ 卡顿看门狗(高峰慢源: 长缓冲但不报错) ============
 * error 状态机只接真错误; 高峰 CDN 拥堵的体感是 video:waiting 持续转圈。
 * 连续缓冲超 STALL_THRESHOLD_MS → 按线路测速结果决定是否自动换源(保进度,
 * 走 changeSource 的历史进度/播放头续播): 有显著更快(省 40%+)的线路才换,
 * 否则继续缓冲 —— 盲轮换去一个同样慢的源只是换一种卡。
 * 守卫/阈值/上限/选目标都在 utils/stallFailover 纯函数里(有单测)。
 * 测速表没数据时先静默补测一轮再评估(单飞, 结果不打扰用户)。
 *
 * 2026-12-28 加了一级前置「卡顿升级」(utils/stallEscalation, 有单测):
 *   短时间多次「停下来加载」(每次都不足 12s, 看门狗不触发) → 自动并行缓存(laneBoost
 *   → 预取路数抬到至少 2 路) → 观察期 BOOST_GRACE_MS 内**不换源** → 观察期后仍卡
 *   才走上面的换源逻辑 → 一段时间不卡了自动退出并行缓存。可在播放器设置里手关。 */
const stallFailoverCount = ref(0)
let stallTimer: number | undefined
let stallSince = 0
let lastStallFailoverAt = 0
let stallQuietTestInFlight = false
/** 上次静默补测时刻: 测速全失败时防止每次 stall 都重跑一轮占带宽 */
let lastStallQuietTestAt = 0

function clearStallTimer(): void {
  if (stallTimer !== undefined) {
    window.clearTimeout(stallTimer)
    stallTimer = undefined
  }
}

/** 归零看门狗(新集/成功恢复播放时调, 见 resetRetry) */
function resetStallWatchdog(): void {
  clearStallTimer()
  stallSince = 0
  stallFailoverCount.value = 0
  lastStallFailoverAt = 0
}

/* ---- 卡顿升级（并行缓存阶梯）---- 状态机在 utils/stallEscalation；这里只接线。
 * 注意：escalation 的计数**不能**跟着 resetStallWatchdog 归零 —— 后者挂在 canplay 上
 *（每次缓冲恢复都会 canplay），那样"多次卡顿"永远攒不够。切集/切源另走 resetStallEscalation。 */
let escalation = createEscalation()
let boostIdleTimer: number | undefined

function clearBoostIdleTimer(): void {
  if (boostIdleTimer !== undefined) {
    window.clearTimeout(boostIdleTimer)
    boostIdleTimer = undefined
  }
}

/** 结束并行缓存：路数回档位值、状态归零（空闲超时 / 用户手关 / 切集） */
function endLaneBoost(): void {
  clearBoostIdleTimer()
  escalation = stopBoost()
  laneBoost.value = false
}

/** 切集 / 切源：卡顿升级状态整体归零（新源重新攒计数） */
function resetStallEscalation(): void {
  endLaneBoost()
}

/** 并行缓存空闲计时：距上次卡顿满 BOOST_IDLE_MS → 自动退出（重新武装 = 每次新卡顿调一次） */
function armBoostIdleTimer(): void {
  clearBoostIdleTimer()
  // 按「距 lastOnsetAt 还差多久」排（不是固定 BOOST_IDLE_MS）: 计时器早触发/刚被续期时
  // 到点复查若没到点就按剩余时间再排 —— 固定时长 + 不重排会让并行缓存永远退不掉。
  const wait = Math.max(1000, escalation.lastOnsetAt + BOOST_IDLE_MS - Date.now())
  boostIdleTimer = window.setTimeout(() => {
    boostIdleTimer = undefined
    if (!isBoosted(escalation)) return
    if (!boostIdleExpired(escalation, Date.now())) {
      armBoostIdleTimer()
      return
    }
    escalation = stopBoost()
    laneBoost.value = false
    telemetry.track('action', { category: 'stall', action: 'parallel-end', label: currentSourceId.value })
  }, wait)
}

/** 记录一次「卡顿起始」并按阶梯决定是否升级为并行缓存。
 *  起播缓冲 / 暂停 / 拖动 / 切源互斥窗口内不计（那些不是「播着又停下来」）。 */
function noteStallForEscalation(): void {
  const v = player.value?.video
  if (!v || v.paused || v.seeking || switchInFlight) return
  if (playerCurrentTime.value <= 0) return // 还没真正播起来 → 起播缓冲，不算
  const now = Date.now()
  escalation = noteStallOnset(escalation, now)
  if (isBoosted(escalation)) {
    armBoostIdleTimer() // 仍在卡 → 续期空闲计时
    return
  }
  if (!autoParallelBuffer.value) return // 用户在播放器设置里关了 → 不自动开
  if (!shouldStartBoost(escalation)) return
  escalation = startBoost(escalation, now)
  laneBoost.value = true
  armBoostIdleTimer()
  telemetry.track('action', {
    category: 'stall',
    action: 'parallel-boost',
    label: currentSourceId.value,
    value: escalation.onsets.length
  })
  toast('info', '检测到连续卡顿，已开启并行缓存')
}

watch(buffering, (b) => {
  // buffering=true(video:waiting) 开始计时; false(canplay/playing) 清表重计
  clearStallTimer()
  if (!b) return
  stallSince = Date.now()
  noteStallForEscalation()
  stallTimer = window.setTimeout(onStallFire, STALL_THRESHOLD_MS)
})

async function onStallFire(): Promise<void> {
  if (!player.value?.video) return
  // 并行缓存观察期：先不换源，给「并行补缓冲」一次机会；过了观察期仍卡 → 走原换源逻辑
  const deferAt = Date.now()
  if (boostDeferringFailover(escalation, deferAt)) {
    telemetry.track('action', { category: 'stall', action: 'parallel-defer', label: currentSourceId.value })
    // ⚠ 必须重排：buffering 期间不会再发 waiting（watch 不会再触发），只 return 的话这段
    //   长卡到点后没人再叫 onStallFire —— 看门狗换源对这次卡顿永久失效（一直转圈）。
    const rest = Math.max(1000, boostGraceRemainingMs(escalation, deferAt))
    stallTimer = window.setTimeout(onStallFire, rest)
    return
  }
  const buildCtx = () => {
    const v = player.value?.video
    if (!v) return null
    return {
      bufferingMs: Date.now() - stallSince,
      msSinceLastFailover: lastStallFailoverAt === 0 ? Infinity : Date.now() - lastStallFailoverAt,
      failoverCount: stallFailoverCount.value,
      paused: v.paused,
      seeking: v.seeking,
      switching: switchInFlight,
      otherSourceCount: (detail.value?.sources.length ?? 1) - 1
    }
  }
  let ctx = buildCtx()
  if (!ctx || !shouldStallFailover(ctx)) return
  // 测速表无有效数据 → 静默补测一轮再评估(单飞防重复起测; 60s 内不重测 ——
  // 补测全失败时避免每次 stall 都重跑一轮占带宽)
  const hasSpeeds = Object.values(lineSpeeds.value).some((ms) => ms >= 0)
  if (!hasSpeeds && Date.now() - lastStallQuietTestAt >= 60_000) {
    if (stallQuietTestInFlight) return
    stallQuietTestInFlight = true
    try {
      await testLines(true)
    } finally {
      stallQuietTestInFlight = false
    }
    lastStallQuietTestAt = Date.now()
    // 补测最坏耗时数十秒(限并发 2 × 8s 超时 × 层数): 期间缓冲很可能已自愈、
    // 用户可能已暂停/拖动/切集 —— await 之后一切守卫取现值复检, 否则会把正常
    // 观看中的用户强行换源(评审 Medium)。buffering false→true 的翻转会被
    // watch 重置 stallSince, 此处重算自然拿到新周期时长。
    if (!buffering.value) return
    ctx = buildCtx()
    if (!ctx || !shouldStallFailover(ctx)) return
  }
  // 候选池(P3)：先按"能否精确对齐到同一集"预过滤，避免把自动换源花在"换过去就是另一集"的源上
  const curSrc = (detail.value?.sources ?? []).find((s) => s.id === currentSourceId.value)
  const curEps = (curSrc?.episodes ?? []).map((e) => e.episode ?? '')
  const allIds = (detail.value?.sources ?? []).map((s) => s.id)
  const candidates = (detail.value?.sources ?? [])
    .filter((s) => s.id !== currentSourceId.value)
    // 自动切源只在优选源（2026-12-25 用户口径）: 服务端下发 tier !== 'preferred' 的源不进候选
    .filter((s) => s.tier === 'preferred')
    .filter((s) => {
      const tier = alignEpisode(
        currentEpisodeIndex.value,
        curEps,
        s.episodes.map((e) => e.episode ?? '')
      ).tier
      return canAutoSwitch(tier)
    })
    .map((s) => s.id)
  const target = pickStallTarget(lineSpeeds.value, currentSourceId.value, candidates)
  telemetry.track('action', {
    category: 'stall',
    action: target ? 'failover' : 'no-target',
    label: currentSourceId.value,
    value: Math.round(ctx.bufferingMs),
    extra: {
      target,
      failoverCount: ctx.failoverCount,
      episodeIndex: currentEpisodeIndex.value,
      curEp: curEps[currentEpisodeIndex.value] ?? '',
      sources: allIds.length,
      alignable: candidates.length
    }
  })
  if (!target) return // 当前已是可选最快(或没有可安全对齐的线路): 继续缓冲, 不折腾
  stallFailoverCount.value += 1
  lastStallFailoverAt = Date.now()
  if (changeSource(target, { auto: 'strict' })) {
    toast('info', '当前线路持续缓冲, 已自动切换到更快线路')
  }
}

onScopeDispose(() => {
  clearStallTimer()
  clearBoostIdleTimer()
})

function handleVideoError(fromDeferred = false): void {
  if (!detail.value) return
  const p = player.value
  if (!p) return
  // 视频级错误上报(此前无 video error 埋点, iOS 卡"正在缓冲"类问题在遥测里是盲区)。
  // 延迟重入(复审项3: 500ms 循环)只报一次, 防无上限刷屏
  const mediaErr = p.video?.error ?? null
  if (!fromDeferred) {
    telemetry.track('error', {
      category: 'video-error',
      action: `code:${mediaErr?.code ?? '-'}`,
      label: currentSrc.value.slice(0, 160),
      value: currentSourceId.value ? 1 : 0,
      extra: {
        mediaMessage: mediaErr?.message ?? '',
        sourceId: currentSourceId.value,
        sourceName: currentSource.value?.name,
        episodeIndex: currentEpisodeIndex.value,
        filmId: detail.value ? String(detail.value.mid) : undefined,
        adFilter: adFilter.value
      }
    })
  }
  // 出错即解除 loading 遮罩(阻塞态), 后续反馈交给 videoErrorMsg/重试/换源流程, 避免遮罩死锁
  loading.value = false
  // 切集互斥窗口内的 error 大多是旧源残余事件: 不立即重试(避免重挂旧 src 与切换打架)。
  // 但"新集本身死链"的 error 也落在窗口内且互斥永不解除(死链无就绪信号) —— 延迟重评估:
  // 500ms 后窗口仍未解除(新源一直没就绪), 以 fromDeferred 绕过互斥守卫补走重试/换源;
  // 已解除则为残余, 忽略。(复审项3: 无 fromDeferred 时二次调用仍命中守卫 → 无限自调度)
  if (switchInFlight) {
    window.setTimeout(() => {
      if (switchInFlight) handleVideoError(true)
    }, 500)
    return
  }

  // 首次 error 且 adFilter 在用 → 推测过滤链路(端侧 blob / 服务端 proxy)故障, 关过滤回退原片
  // (关 adFilter → watch(adFilter) 重算 playSrc 为原始直链; 原生播放器另有自己的 Toast)
  if (
    retryCount.value === 0 &&
    adFilter.value &&
    currentSrc.value &&
    reM3u8.test(currentSrc.value)
  ) {
    adFilter.value = false
    toast('warning', '广告过滤异常, 已回退原片')
    return
  }

  if (retryCount.value < MAX_SAME_SOURCE_RETRIES) {
    const delay = RETRY_DELAYS_MS[retryCount.value] ?? 4000
    retryCount.value += 1
    videoErrorMsg.value = `加载失败, ${Math.round(delay / 1000)} 秒后第 ${retryCount.value} 次重试…`
    if (retryTimer !== undefined) {
      window.clearTimeout(retryTimer)
    }
    retryTimer = window.setTimeout(() => {
      retryTimer = undefined
      const next = playSrc.value
      if (!next || !player.value) return
      const cur = currentTimePersisted.value // 记忆当前时间, 重试后跳回去
      try {
        playerLoad(next, playSrcType.value || guessMime(next))
        if (cur > 0) {
          const off = onPlayerEvent('loadedmetadata', () => {
            try {
              if (player.value) player.value.currentTime = cur
            } catch {
              /* ignore */
            }
            off()
          })
        }
        void playerPlay()
      } catch {
        // load 调用本身失败极少见; 直接落到换源
        fallbackSwitchSource()
      }
    }, delay)
    return
  }

  // 同源重试上限, 换下一个源
  resetRetry()
  fallbackSwitchSource()
}

/** 全源轮换计数: 每次自动换源 +1, 全部轮换完后停止自动切换给终态(P2-7)。 */
let fallbackRounds = 0
function fallbackSwitchSource(): void {
  if (!detail.value) return
  // 切集互斥窗口内不做自动换源: 旧源在切换瞬间的 error 属于残余事件, 等新源就绪后再评估
  if (switchInFlight) return
  const sources = detail.value.sources
  const curIdx = sources.findIndex((s) => s.id === currentSourceId.value)
  // 单源影片没有可换的目标: 直接给终态文案, 不落"正在尝试切换"的空头承诺
  if (curIdx < 0 || sources.length <= 1) {
    videoErrorMsg.value = '播放失败，请稍后重试或更换播放源（右上角「更多」）'
    return
  }
  // 自动切源只在优选源（2026-12-25 用户口径）: 错误轮换也只在 tier === 'preferred' 的源里轮
  const preferred = sources.filter((s) => s.tier === 'preferred')
  // 没有可切的优选源（含「只有当前源是优选源」）/ 全部优选源都轮换过一轮 → 停止自动切换给终态
  const hasOtherPreferred = preferred.some((s) => s.id !== currentSourceId.value)
  if (!hasOtherPreferred || fallbackRounds >= preferred.length) {
    videoErrorMsg.value = '所有播放源均不可用，请稍后点击画面重试'
    return
  }
  fallbackRounds += 1
  videoErrorMsg.value = '当前播放源不可用，正在尝试切换…'
  const curPrefIdx = preferred.findIndex((s) => s.id === currentSourceId.value)
  const targetSource = preferred[(curPrefIdx + 1) % preferred.length]
  if (!targetSource || targetSource.id === currentSourceId.value) return
  // 换源统一走 changeSource（含跨源集对齐）；error 路径已"播不了"，用 loose 放行兜底档
  changeSource(targetSource.id, { auto: 'loose' })
}

/** 记忆错误发生时的播放进度, 重试后用. */
const currentTimePersisted = computed(() => {
  try {
    return player.value?.currentTime ?? 0
  } catch {
    return 0
  }
})

function guessMime(url: string): string {
  if (/\.m3u8(\?|#|$)/i.test(url)) return 'application/x-mpegURL'
  if (/\.mp4(\?|#|$)/i.test(url)) return 'video/mp4'
  if (/\.webm(\?|#|$)/i.test(url)) return 'video/webm'
  return ''
}

/** ---------- 生命周期 ---------- */
onMounted(async () => {
  await loadPlayInfo()
  // 等 DOM 渲染完成后再 init player
  await nextTick()
  if (playerEl.value) {
    initPlayer(playerEl.value)
    // ArtPlayer 初始化后会在容器内构建 .art-video-player 根节点 — 它就是全屏元素,
    // 覆盖层宿主指向它, Teleport 即把覆盖层迁进去
    playerOverlayHost.value = (player.value?.template.$player as HTMLElement | null) ?? null
    selfCheckArtDom()
    onPlayerEvent('ended', () => {
      // 自然播完: 清理本集播放记忆(无论是否开自动连播; 开连播时 playNextAuto 内还会清一次, 幂等)
      clearEpisodeMemory(detail.value?.mid, currentSourceId.value, currentEpisodeIndex.value)
      if (autoPlayNext.value && hasNext.value) {
        playNextAuto(true)
      }
    })
    onPlayerEvent('error', () => {
      handleVideoError()
    })
    onPlayerEvent('canplay', () => {
      videoErrorMsg.value = ''
      resetRetry()
    })
    // 跳片尾自动播下一集 (按 filmId 配置, 默认 60s, 0=关闭)
    onPlayerEvent('timeupdate', onPlayerTimeUpdateForSkipOutro)
    // 诊断日志: 跳秒(seek)时打印位置与弹幕状态, 便于排查"跳秒后弹幕长期不出现"
    onPlayerEvent('seeked', () => {
      const t = player.value?.currentTime
    })
    // 全屏状态: 触屏手势(长按2x/横滑快进退)仅真全屏启用。§C7: 两个 art 事件都重读两标志 ——
    // 进真全屏时 artplayer 会先退网页全屏(art.fullscreenWeb=false, dist def(art,'fullscreenWeb')),
    // 只在各自事件里各读一个会漏掉联动; fullscreenwebchange 补齐网页全屏缺口(此前只翻 fullscreen)
    const syncFullscreenFlags = (): void => {
      const p = player.value
      isPlayerFullscreen.value = !!p?.fullscreen
      isPlayerFullscreenWeb.value = !!p?.fullscreenWeb
    }
    onPlayerEvent('fullscreenchange', syncFullscreenFlags)
    onPlayerEvent('fullscreenwebchange', syncFullscreenFlags)
    // 控制条显隐(ArtPlayer 'control' 事件, usePlayer 派生): 驱动全屏左上角标题层同步出现/消失
    onPlayerEvent('useractive', () => {
      playerControlsVisible.value = true
    })
    onPlayerEvent('userinactive', () => {
      playerControlsVisible.value = false
      // §C7 useractive 语义核对: ArtPlayer 在 video:timeupdate 里按 CONTROL_HIDE_TIME(3s)收控制条
      // (dist Control 组件), 收起条件含 isHover($bottom) —— 选集面板不在 $bottom 范围, 播放中会被
      // 当作"无操作"收走, 「选集」按钮跟着消失, 面板无法再经按钮收起。面板打开期间收到 userinactive
      // 立即把 controls.show 重新置 true('control' true 会复位 art 的隐藏计时器, 桌面 mousemove /
      // 点击路径不变); 同步链内类名先移后加, 无视觉闪烁。面板关掉后不干预, 恢复原生显隐节奏。
      if (episodePickerOpen.value) {
        const p = player.value
        try {
          if (p) p.controls.show = true
        } catch {
          /* ignore */
        }
      }
    })
  }
  if (typeof window !== 'undefined') {
    window.addEventListener('keydown', handleKeydown)
    window.addEventListener('keyup', handleKeyup)
    // 失焦时落定，避免长按中切窗口导致预览态卡住
    window.addEventListener('blur', commitSeekPreview)
  }
})

onBeforeRouteLeave(() => {
  flushHistory()
  // 卸载播放器（onScopeDispose 也会兜底，但提前 dispose 可避免短暂的画面残留）
  disposePlayer()
  if (loadingFallbackTimer !== undefined) {
    window.clearTimeout(loadingFallbackTimer)
    loadingFallbackTimer = undefined
  }
  // 移动端 10s 兜底定时器同样清理(否则离页后仍触发, 向已卸载组件的 loading 写值 + 误报埋点)
  if (mobileExtraTimeout !== undefined) {
    window.clearTimeout(mobileExtraTimeout)
    mobileExtraTimeout = undefined
  }
  cancelPendingResolve() // 在途的过滤/加载请求立即终止
  prefetchAbort?.abort() // 在途的下一集预取一并取消
  clearFilteredTextCache() // 下一集过滤文本缓存一并清空(换片后旧片源的缓存无意义)
  revokeCurrentBlob() // 释放端侧过滤遗留的 blob: URL, 防内存泄漏
  if (typeof window !== 'undefined') {
    window.removeEventListener('keydown', handleKeydown)
    window.removeEventListener('keyup', handleKeyup)
    window.removeEventListener('blur', commitSeekPreview)
  }
})

/** 监听 query 变化（仅 id / source / episode），仅在 path 仍为 /play 时响应；
 *  selectEpisode 内部会调用 router.replace 主动同步 query —— 此 watch 在那种情况下
 *  仅做一次幂等检查，发现 store state 与 query 已一致则跳过。 */
watch(
  () => [route.query.id, route.query.source, route.query.episode],
  ([qId, qSource, qEpisode]) => {
    if (route.path !== '/play') return
    if (!detail.value) return
    if (String(qId ?? '') !== String(detail.value.mid)) {
      // 影片切换 → 重新拉取
      void loadPlayInfo()
      return
    }
    const wantSource = String(qSource ?? '')
    const wantEpisode = Number(qEpisode ?? 0)
    if (
      wantSource &&
      (wantSource !== currentSourceId.value || wantEpisode !== currentEpisodeIndex.value)
    ) {
      const src = detail.value.sources.find((s) => s.id === wantSource)
      if (!src) return
      const ep = src.episodes[wantEpisode]
      if (!ep) return
      currentSourceId.value = wantSource
      currentEpisodeIndex.value = wantEpisode
      videoErrorMsg.value = ''
      applyCurrentEpisodeToPlayer(Number(route.query.currentTime) || 0)
    }
  }
)
</script>

<template>
  <div class="jc-play-view container-page py-[var(--jc-space-6)]">
    <!-- 错误：API 失败 -->
    <BaseEmpty
      v-if="loadError && !loading"
      :title="loadError"
      description="影片暂时无法播放，请稍后重试"
    >
      <template #action>
        <BaseButton variant="gradient" size="lg" @click="router.push('/index')">
          返回首页
        </BaseButton>
      </template>
    </BaseEmpty>

    <!-- 主内容 -->
    <template v-if="!loadError">
      <!-- 主栅格: lg+ 左视频/简介 + 右选集; 小屏单栏堆叠 -->
      <div class="jc-play-grid">
        <section class="jc-play-grid__main flex flex-col gap-[var(--jc-space-5)]">
          <!-- 播放器容器 -->
          <BaseEmpty
            v-if="noPlayableSources"
            title="该影片暂无可播放剧集"
            description="可尝试切换其它影片, 或稍后再来"
          />
          <div
            v-else
            class="jc-player-wrap"
        :class="{ 'is-danmu-none': danmuNone, 'is-danmu-off': danmuOff, 'is-danmu-pending': danmuPending }"
        @click.capture="onWrapClickCapture"
            :data-loading="loading ? '1' : '0'"
            @touchstart="onPlayerTouchStart"
            @touchmove="onPlayerTouchMove"
            @touchend="onPlayerTouchEnd"
            @touchcancel="onPlayerTouchEnd"
          >
            <!-- jc-player--mobile: 视口<768 时加, 用于非全屏隐藏「下一集」等纯桌面控件(样式见 .jc-player--mobile) -->
            <div ref="playerEl" class="jc-player" :class="{ 'jc-player--mobile': isMobile }" tabindex="0"></div>
            <!-- 覆盖层(全屏可见的关键): 全屏元素 = ArtPlayer 的 .art-video-player 容器, 覆盖层必须
                 Teleport 进它内部, 否则全屏时 DOM 在全屏元素之外 → 全部不可见
                 (右上角广告角标/手势提示消失的根因)。player 未初始化时宿主为空 → 留在原位。 -->
            <Teleport :to="playerOverlayHost || 'body'" :disabled="!playerOverlayHost">
              <!-- 弹幕渲染层由 artplayer-plugin-danmuku 插件自建(画布层), 不再需要独立 stage;
                   插件的开关/设置面板挂在控制条中部, 全屏/非全屏均可见 -->
              <!-- 长按临时倍速提示(顶部居中) -->
              <div v-if="gestureRateHint" class="jc-player-gesture jc-player-gesture--rate" aria-hidden="true">
                {{ gestureRateHint }}
              </div>
              <!-- 横滑刮擦预览(底部): 迷你进度条(目标+当前位置) + 文本 -->
              <div v-if="gestureSeekHint" class="jc-player-gesture jc-player-gesture--seek" aria-hidden="true">
                <div class="jc-player-gesture__bar">
                  <div class="jc-player-gesture__fill" :style="{ width: gestureSeekHint.percent + '%' }" />
                  <div class="jc-player-gesture__cur" :style="{ left: gestureSeekHint.curPercent + '%' }" />
                </div>
                <div class="jc-player-gesture__text">{{ gestureSeekHint.text }}</div>
              </div>
              <!-- 右上角角标组: 广告过滤 + 分辨率 同行(间距 8px) -->
              <div class="jc-player-badges">
                <!-- I-017: 广告过滤状态角标(常驻, 右上角, 六态) -->
                <div
                  v-if="adFilterBadge"
                  class="jc-player-adtag"
                  :data-kind="adFilterBadge.kind"
                >
                  {{ adBadgeText }}
                </div>
                <!-- 分辨率打标: 常驻(广告角标右侧), 反映当前实际画质; hls.js 码率切换实时更新,
                     加载中隐藏(切集瞬间旧分辨率会误导) -->
                <div
                  v-if="videoSize && !loading"
                  class="jc-player-res"
                  aria-hidden="true"
                >
                  {{ resolutionLabel(videoSize.width, videoSize.height) }}
                </div>
              </div>
              <!-- 全屏左上角: 影片名 · 该集名称。显隐跟随控制条(useractive/userinactive, 暂停常显),
                   与右上角角标垂直居中对齐、顶部留 safe-area 空隙避开状态栏(样式见 jc-player-title) -->
              <div
                v-if="isPlayerFullscreen && (playerControlsVisible || paused) && detail"
                class="jc-player-title"
                aria-hidden="true"
              >
                {{ detail.name }}<template v-if="currentEpisode"> · {{ currentEpisode.episode }}</template>
              </div>
              <!-- loading(取数据/过滤解析/切集): 阻塞态, 拦截点击(此前 pointer-events:none 会穿透到
                   控制条, 未就绪也能点全屏), 并给出阶段文案; buffering(播放中缓冲): 仅 spinner, 保持可点暂停。
                   必须放在 Teleport 内: 全屏元素是 .art-video-player 容器, 留在外面则全屏时不可见 -->
              <div
                v-if="loading || buffering"
                class="jc-player-loading"
                :class="{ 'jc-player-loading--blocking': loading }"
                role="status"
                aria-live="polite"
              >
                <span class="jc-player-loading__spinner" />
                <span v-if="loading" class="jc-player-loading__text">{{ loadingHint }}</span>
              </div>
              <div v-if="videoErrorMsg" class="jc-player-error" role="alert">
                {{ videoErrorMsg }}
              </div>
              <!-- §C7 全屏选集面板(方案 B): 控制条「选集」按钮唤出, Teleport 进 art 根保证全屏可见;
                   复用 EpisodeTabs, props 与右侧 aside 同款(含 playing-source-id)。触发条件=真全屏或
                   网页全屏(episodePickerAvailable, 补 fullscreenWeb 缺口); @click.stop + touch
                   stopPropagation: 点击不穿透到 art(防误触发播放器行为), 触摸不上冒 jc-player-wrap
                   (防横滑刮擦手势误 seek)。z-index 65 盖过控制条(.art-bottom z=60), 样式见 .jc-fs-picker -->
              <div
                v-if="episodePickerOpen && episodePickerAvailable && detail"
                class="jc-fs-picker"
                role="dialog"
                aria-label="选集"
                aria-modal="true"
                data-focusable="true"
                @click.stop
                @touchstart.stop
                @touchmove.stop
                @touchend.stop
                @touchcancel.stop
              >
                <div class="jc-fs-picker__body">
                  <EpisodeTabs
                    :sources="detail.sources"
                    :current-source-id="currentSourceId"
                    :playing-source-id="currentSourceId"
                    :speed-testing="testingLines"
                    :current-episode="currentEpisode?.link ?? ''"
                    :watched-links="watchedLinks"
                    :speeds="lineSpeeds"
                    :film-name="detail.name"
                    @change-source="handlePickerChangeSource"
                    @select="handlePickerSelect"
                  />
                </div>
              </div>
              <!-- 弹幕设置面板已由 artplayer-plugin-danmuku 插件原生提供(apd-config-panel), 自建面板已删 -->
            </Teleport>
          </div>

          <!-- 当前播放信息 + 控件: 桌面端 操作按钮组与标题同行(靠右), 移动端按钮组另起一行 -->
          <header
            v-if="detail"
            class="jc-play-info"
          >
            <!-- 标题行: 影片名 + 当前集名称(超长单行省略); 桌面端按钮组由 CSS 落到本行右侧 -->
            <h1 class="jc-play-info__title text-[length:var(--jc-fs-lg)] font-[var(--jc-fw-bold)] text-primary leading-[var(--jc-lh-snug)]">
              <span class="jc-play-info__name">{{ detail.name }}</span>
              <span v-if="currentEpisode" class="jc-play-info__episode text-secondary text-[length:var(--jc-fs-sm)]">
                · {{ currentEpisode.episode }}
              </span>
            </h1>
            <!-- 标签行 -->
            <div class="jc-play-info__tags flex flex-wrap items-center gap-[var(--jc-space-2)]">
              <BaseTag
                v-for="t in tagList"
                :key="t"
                variant="default"
                size="sm"
              >
                {{ t }}
              </BaseTag>
              <RouterLink
                :to="{ path: '/filmDetail', query: { link: String(detail.mid) } }"
                class="jc-play-info__detail-link"
              >
                查看完整介绍 ›
              </RouterLink>
            </div>

        <!-- PC / 移动: 主操作区只留高频(下集 / 收藏 / 切到最快);
             自动连播 / 过滤广告 / 线路测速 / 跳过设置 默认收进"更多"下拉, 减少拥挤。
             桌面端由 .jc-play-info 的栅格放到标题行右侧(与影片名同行), 移动端留在标签行下方。 -->
        <div class="jc-play-toolbar jc-play-toolbar--main">
          <!-- 组1 播放控制 -->
          <div class="jc-pt-group jc-pt-group--primary">
            <BaseButton variant="gradient" size="lg" :disabled="!hasNext" @click="() => playNext()">
              <template #icon><BaseIcon name="skip-next" size="18px" /></template>
              下集
            </BaseButton>
          </div>
          <!-- 组2 操作 -->
          <div class="jc-pt-group">
            <!-- 收藏: 纯图标(空心=未收藏 / 实心+品牌色=已收藏), 文案走 aria-label + title -->
            <BaseButton
              variant="outline"
              size="lg"
              class="jc-pt-fav"
              :class="favorited ? 'jc-toggle--on' : ''"
              :aria-pressed="favorited"
              :aria-label="favorited ? '已收藏' : '收藏'"
              :title="favorited ? '已收藏' : '收藏'"
              @click="toggleFavorite"
            >
              <template #icon>
                <BaseIcon :name="favorited ? 'star' : 'star-outline'" size="18px" />
              </template>
            </BaseButton>
            <!-- 切到最快: 仅在有更快线路时出现 -->
            <BaseButton v-if="fastestLineId && fastestLineId !== currentSourceId" variant="ghost" size="lg" @click="switchToFastest">
              <template #icon><BaseIcon name="skip-next" size="18px" /></template>
              切到最快
            </BaseButton>
            <!-- 分享: 点击复制链接 -->
            <BaseButton variant="ghost" size="lg" :aria-label="shareLabel" :title="shareLabel" @click="handleShare">
              <template #icon><BaseIcon name="share" size="18px" /></template>
              {{ shareLabel }}
            </BaseButton>
            <!-- 更多: 收纳 自动连播 / 过滤广告 / 线路测速 / 跳过设置 -->
            <div class="jc-pt-more">
              <BaseButton variant="outline" size="lg" :aria-expanded="moreActionsOpen" @click="moreActionsOpen = !moreActionsOpen">
                <template #icon><BaseIcon name="menu" size="18px" /></template>
                更多
              </BaseButton>
              <!-- 点击空白处关闭 (开关项不关菜单, 故需此遮罩兜底) -->
              <div v-if="moreActionsOpen" class="jc-pt-more__backdrop" @click="moreActionsOpen = false" />
              <Transition name="jc-fade">
                <div v-if="moreActionsOpen" class="jc-pt-more__panel">
                  <!-- 开关项(自动连播/过滤广告/弹幕)已移入播放器原生显示设置面板(R4); 动作项: 点击后关菜单 -->
                  <button type="button" class="jc-pt-more__item" :class="testingLines ? 'is-loading' : ''" @click="testLines(); moreActionsOpen = false">
                    <BaseIcon name="refresh" size="16px" />
                    <span class="jc-pt-more__item-label">播放测速</span>
                  </button>
                  <button type="button" class="jc-pt-more__item" @click="router.push('/settings'); moreActionsOpen = false">
                    <BaseIcon name="settings" size="16px" />
                    <span class="jc-pt-more__item-label">全局播放设置</span>
                  </button>
                  <button type="button" class="jc-pt-more__item" @click="clearFilmCache">
                    <BaseIcon name="trash" size="16px" />
                    <span class="jc-pt-more__item-label">清理本视频播放缓存</span>
                  </button>
                </div>
              </Transition>
            </div>
          </div>
        </div>
      </header>

      <!-- 跳过片头/片尾设置已迁入**播放器设置浮窗**（2026-11-06 用户要求；3 行：开关 / 片头 / 片尾，
           时长用 10s 一档 0–180s 的 selector）。顺带修掉此处原留档问题：原 BaseDialog 默认 teleport 到
           body，全屏内唤起会落在全屏元素外不可见；现在入口在播放器设置面板里，全屏下天然可见。 -->


      <!-- 播放设置面板已移入 Teleport (见上方)，全屏可见。此处不再重复渲染。 -->


        </section>

        <!-- 右侧选集 (PC: 视频右边, 与左列等高, 两层 tab 固定仅集列表滚动; 小屏堆叠到下方).
             playing-source-id: 播放页 playing==active 恒成立 → 组件按"播放页=激活态"语义不出 ▶ 标(方案 §C6 #3, 契约补全);
             speed-testing: 测速进行中 → 源 tab 测速点转脉冲(方案 §C6 #1). -->
        <aside v-if="detail" class="jc-play-grid__aside">
          <div class="jc-play-grid__aside-inner">
            <EpisodeTabs
              :sources="detail.sources"
              :current-source-id="currentSourceId"
              :playing-source-id="currentSourceId"
              :speed-testing="testingLines"
              :current-episode="currentEpisode?.link ?? ''"
              :watched-links="watchedLinks"
              :speeds="lineSpeeds"
              :film-name="detail.name"
              @change-source="changeSource"
              @select="selectEpisode"
            />
          </div>
        </aside>
      </div>

      <!-- 相关推荐: 移到栅格下方整行展示 -->
      <section v-if="visibleRelate.length" class="jc-play-relate mt-[var(--jc-space-8)]">
        <RelatedList :items="visibleRelate" title="相关推荐" />
      </section>
    </template>
  </div>
</template>

<style scoped>
.jc-play-view {
  min-height: 60vh;
  /* 2026-12-29 用户：播放页跟其它页一样加宽（走全站容器 1280/1520/1720/1920）。
     去掉了原来 1600 的单独封顶；右栏（选集栏）宽度保持不变（固定在 393 = 旧 1600 封顶时的宽度）。 */
}

/* 播放器容器：16:9 自适应 */
.jc-player-wrap {
  position: relative;
  width: 100%;
  background-color: var(--jc-bg-media);
  border-radius: var(--jc-radius-lg);
  overflow: hidden;
  aspect-ratio: 16 / 9;
  box-shadow: var(--jc-shadow-xl);
}

.jc-player {
  position: absolute;
  inset: 0;
  width: 100% !important;
  height: 100% !important;
  outline: none;
}

.jc-player:focus,
.jc-player:focus-visible {
  outline: none;
}

/* 弹幕渲染层已由 artplayer-plugin-danmuku 插件自建(画布层挂在 .art-video-player 内),
 * 不再需要独立 stage 容器; 插件 UI(apd-toggle 开关 / apd-config-panel 设置面板)样式由插件内置。 */

/* 移动端非全屏: 隐藏插件的「弹幕开关」按钮(apd-toggle, 控制条中部) —— 用户要求 A2:
 * 移动端非全屏不放弹幕开关; 全屏时恢复(容器类 .art-fullscreen 加在 .art-video-player 上)。
 * 弹幕设置面板(apd-config-panel)不受影响, 任何端都可打开。 */
.jc-player--mobile :deep(.apd-toggle) {
  display: none !important;
}
.jc-player--mobile :deep(.art-video-player.art-fullscreen) .apd-toggle {
  display: none;
}

/* 弹幕结果未回（idle/loading）：两个按钮都先隐藏 —— 避免"先闪出来、拿到结果又消失"（2026-11-06 用户要求） */
.jc-player-wrap.is-danmu-pending :deep(.apd-toggle),
.jc-player-wrap.is-danmu-pending :deep(.apd-config) {
  display: none;
}

/* ===== 播放器设置浮窗：跳过时长行的「[−] 数字 [＋]」控件 + 面板高度按内容自适应（2026-11-06） =====
 * artplayer 的 .art-settings 高度是 resize() 内联写死的「行数 × 35px」，
 * 「跳过片头片尾」开关一关、两行 display:none 之后仍按原行数占高 → 留两行空白。
 * 改成按内容自适应（内联样式必须 !important 覆盖；面板自身有 max-height + overflow-y 兜底）。 */
.jc-player-wrap :deep(.art-settings) {
  height: auto !important;
}
/* 时长两行已不是 selector：点整行没有行为，去掉手型光标 */
.jc-player-wrap :deep(.art-setting-item[data-name='jc-skip-intro']),
.jc-player-wrap :deep(.art-setting-item[data-name='jc-skip-outro']) {
  cursor: default;
}
.jc-player-wrap :deep(.jc-skip-num) {
  display: flex;
  align-items: center;
  gap: 4px;
}
.jc-player-wrap :deep(.jc-skip-num__btn) {
  width: 22px;
  height: 22px;
  padding: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--jc-border-on-media);
  border-radius: 6px;
  background: transparent;
  color: inherit;
  font-size: 14px;
  line-height: 1;
  cursor: pointer;
}
.jc-player-wrap :deep(.jc-skip-num__btn:hover) {
  background: var(--jc-on-media-hover);
}
.jc-player-wrap :deep(.jc-skip-num__input) {
  width: 54px;
  height: 22px;
  padding: 0 2px;
  border: 1px solid var(--jc-border-on-media);
  border-radius: 6px;
  background: transparent;
  color: inherit;
  font-size: 13px;
  text-align: center;
  outline: none;
  appearance: textfield;
  -moz-appearance: textfield;
}
.jc-player-wrap :deep(.jc-skip-num__input:focus) {
  border-color: var(--jc-brand-purple);
}
/* 纯数字输入，不要 spinner */
.jc-player-wrap :deep(.jc-skip-num__input::-webkit-outer-spin-button),
.jc-player-wrap :deep(.jc-skip-num__input::-webkit-inner-spin-button) {
  appearance: none;
  margin: 0;
}

/* 本集无弹幕（2026-11-06 用户要求）：**隐藏**设置图标（隐藏后自然点不到、也不弹面板）；
 * 弹幕开关保留但置灰 + 原生 title 提示「本集无弹幕」（保留 pointer-events，否则 title 悬停不触发）。 */
.jc-player-wrap.is-danmu-none :deep(.apd-toggle) {
  opacity: 0.4;
  cursor: not-allowed;
}
.jc-player-wrap.is-danmu-none :deep(.apd-config) {
  display: none;
}
/* 有弹幕但用户把弹幕关掉了 → 隐藏设置按钮（开关本身保留，便于再打开） */
.jc-player-wrap.is-danmu-off :deep(.apd-config) {
  display: none;
}

/* 2026-12-29：桌面端播放器不再封顶 1280 居中（容器放宽后左列多出的宽度给播放器，右栏宽不动） */

/* 加载占位：暗色遮罩 + 胶囊容器内 3 个跳动圆点 + 文字
   (原版仅半透明圆点、无遮罩无 z-index, 亮画面上几乎看不见) */
/* 触屏手势提示(全屏, Teleport 在 .art-video-player 内): 长按3x = 顶部居中胶囊; 刮擦 = 底部进度条面板。
   共用胶囊底样式, 位置/尺寸由修饰类覆盖; 不拦截触摸。
   z-index 65: ArtPlayer 控制条 .art-bottom 是 60, 提示需盖过它。 */
.jc-player-gesture {
  position: absolute;
  z-index: 65;
  padding: 8px 16px;
  border-radius: 999px;
  background-color: var(--jc-scrim-strong);
  color: var(--jc-on-accent);
  font-size: 14px;
  letter-spacing: 0.5px;
  white-space: nowrap;
  pointer-events: none;
}
/* 长按 3x: 顶部居中(避开右上角广告角标) */
.jc-player-gesture--rate {
  left: 50%;
  top: calc(var(--jc-space-4) + env(safe-area-inset-top, 0px));
  transform: translateX(-50%);
}
/* 刮擦预览: 底部居中(悬在控制条上方), 面板含迷你进度条 + 文本行 */
.jc-player-gesture--seek {
  left: 50%;
  bottom: calc(72px + env(safe-area-inset-bottom, 0px));
  transform: translateX(-50%);
  width: min(420px, 72%);
  padding: 10px 14px;
  border-radius: 12px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.jc-player-gesture__bar {
  position: relative;
  height: 4px;
  border-radius: 999px;
  background-color: var(--jc-on-media-active);
}
/* 目标位置 = 白色填充; 当前位置 = 灰点(对照) */
.jc-player-gesture__fill {
  position: absolute;
  top: 0;
  bottom: 0;
  left: 0;
  border-radius: 999px;
  background-color: var(--jc-on-accent);
}
.jc-player-gesture__cur {
  position: absolute;
  top: 50%;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background-color: var(--jc-text-on-media-3);
  transform: translate(-50%, -50%);
}
.jc-player-gesture__text {
  text-align: center;
  font-size: 13px;
}

/* ===== §C7 全屏选集面板(Teleport 进 art 根) ===== */
/* 「选集」控件按钮的显隐规则已挪到文末的**全局样式块**（2026-11-06）：
   需要匹配被 artplayer 搬进 <body> 的播放器元素，作用域（祖先）选择器够不到，见那里的注释。 */

/* 全屏选集面板（2026-11-06 重做）：对齐**播放器自带设置浮窗**(.art-settings)的样式与定位 ——
 * 右下角贴控制条上沿、max-height 60vh、var(--jc-scrim-strong) + 背景模糊、圆角 6px、内容自身滚动。
 * 不再是"右侧全高玻璃抽屉"，也不再自带标题栏（设置浮窗同样没有；关闭靠再点一次控制条按钮 / Esc）。
 * 定位口径照抄 artplayer：right = 浮层间距，bottom ≈ 控制条高度。
 * 注：此处的 backdrop-filter 与 artplayer 自带浮窗同款，仅播放器浮层使用；站点主样式仍守 chrome61 铁律。 */
.jc-fs-picker {
  position: absolute;
  z-index: 65; /* 盖过控制条(.art-bottom z=60) */
  right: 20px;
  bottom: 74px; /* 控制条 60 + 14 气口，与设置浮窗视觉同高 */
  width: min(360px, calc(100vw - 40px));
  max-height: 60vh;
  display: flex;
  flex-direction: column;
  border-radius: 6px; /* = artplayer --art-border-radius */
  background-color: var(--jc-scrim-strong); /* = artplayer 浮窗底 */
  -webkit-backdrop-filter: saturate(180%) blur(20px);
  backdrop-filter: saturate(180%) blur(20px);
  box-shadow: 0 8px 24px var(--jc-shadow-tint);
  overflow: hidden;
}
/* 移动端：同款锚定（仍在控制条上沿），仅收窄留白与限高 */
@media (max-width: 767px) {
  .jc-fs-picker {
    right: 12px;
    bottom: 64px;
    width: min(320px, calc(100vw - 24px));
    max-height: 56vh;
  }
}

/* 面板内容区: 两层 tab(源条/分段)固定, 集网格占满剩余高纵滚 —— 与右侧 aside(§C6 前既有收口)同款 */
.jc-fs-picker__body {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  padding: var(--jc-space-3) var(--jc-space-4) var(--jc-space-5);
}
.jc-fs-picker__body :deep(.jc-episodes) {
  flex: 1 1 auto;
  min-height: 0;
}
.jc-fs-picker__body :deep(.jc-source-bar),
.jc-fs-picker__body :deep(.jc-episode-segments) {
  flex: 0 0 auto;
}
.jc-fs-picker__body :deep(.jc-source-tabs) {
  flex: 1 1 0;
  min-width: 0;
}
/* 弹窗内列数（2026-11-06 用户要求）：长名**每行 1 个**、短名（compact）**每行 2 个** —— 大按钮、好点选。 */
.jc-fs-picker__body :deep(.jc-episode-grid) {
  grid-template-columns: repeat(1, minmax(0, 1fr));
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
  /* clip 另一轴, 避免 CSS 规范把 overflow-y 强制成 auto 造成嵌套滚动 */
  overflow-x: clip;
  align-content: start;
  padding-right: var(--jc-space-1);
  /* 滚动条与滚动链统一由 .jc-scrollauto + .jc-scroll-y(EpisodeTabs 挂在网格上)接管：
     静止隐藏 / 滚动显 6px 细条 / 可滚时才锁纵向滚动链。原先这里写死的 overscroll-behavior:contain
     会在网格无可滚时把滚轮吃掉，已移除。 */
}
/* 短名紧凑（compact）：每行 2 个（见上条口径说明） */
.jc-fs-picker__body :deep(.jc-episode-grid--compact) {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.jc-player-loading {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
  align-items: center;
  justify-content: center;
  /* 遮罩: 压暗旧画面, 保证 loading 在任何视频底色上都可辨识
     z-index 75: ArtPlayer loading=70/bottom=60, 阻塞态需盖过控制条 */
  background-color: var(--jc-scrim);
  backdrop-filter: blur(2px);
  z-index: 75;
  pointer-events: none;
}
/* loading(非 buffering)为阻塞态: 拦截点击, 不穿透到播放器控制条(未就绪不可暂停/全屏) */
.jc-player-loading--blocking {
  pointer-events: auto;
  cursor: progress;
}
.jc-player-loading__text {
  color: var(--jc-text-on-media);
  font-size: 13px;
  text-shadow: 0 1px 4px var(--jc-shadow-tint);
}
/* 圆形 spinner: 用显式 px 而非 em —— 本层在播放器根节点之外, em 按根字号算不准。 */
.jc-player-loading__spinner {
  width: 44px;
  height: 44px;
  border-radius: 9999px;
  border: 4px solid var(--jc-border-on-media);
  border-top-color: var(--jc-on-accent);
  box-shadow: 0 0 12px var(--jc-glow-tint);
  animation: jc-play-spin 0.8s linear infinite;
}
@keyframes jc-play-spin {
  to {
    transform: rotate(360deg);
  }
}

.jc-player-error {
  position: absolute;
  left: var(--jc-space-3);
  bottom: var(--jc-space-3);
  /* 盖过 jc-player-loading(z-75): 阻塞期错误提示(重试倒计时等)必须可见 */
  z-index: 78;
  padding: var(--jc-space-2) var(--jc-space-3);
  background-color: var(--jc-scrim-strong);
  color: var(--jc-on-accent);
  font-size: var(--jc-fs-sm);
  border-radius: var(--jc-radius-md);
  pointer-events: none;
}

/* 当前播放信息块: 移动端竖排(标题 / 标签 / 按钮条 顺序堆叠) */
.jc-play-info {
  display: flex;
  flex-direction: column;
  gap: var(--jc-space-2);
}

.jc-play-info__title :deep(a) {
  color: inherit;
  text-decoration: none;
}

/* 移动端: "· 当前集"与影片名同行, 用 margin 拉开间距(桌面端改用 flex gap) */
.jc-play-info__episode {
  margin-left: var(--jc-space-2);
}

/* 平板及以上(≥768px): 首行 = 标题(可单行省略) + 操作按钮组(靠右), 标签行独占第二行。
   断点对齐 useViewMode 的 tablet 档(768-1023) —— 900px 左右也能把按钮收到标题行右侧;
   仅移动端(<768)保持"按钮另起一行"。
   仅在渲染了 PC/移动按钮组时切换为栅格(:has 守卫不动级联)。 */
@media (min-width: 768px) {
  .jc-play-info:has(.jc-play-toolbar--main) {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    align-items: center;
    column-gap: var(--jc-space-3);
    row-gap: var(--jc-space-2);
  }
  .jc-play-info:has(.jc-play-toolbar--main) .jc-play-info__title {
    grid-area: 1 / 1;
    display: flex;
    align-items: baseline;
    gap: var(--jc-space-2);
    min-width: 0;
  }
  /* 影片名 / 当前集名称: 各自单行 + 溢出省略号。
     集名优先保持可读(不参与收缩, 最多占半行), 影片名负责让位收缩 →
     影片名过长时先截影片名, 集名过长时才轮到它自己截断 */
  .jc-play-info__name,
  .jc-play-info__episode {
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .jc-play-info__name {
    flex: 0 1 auto;
  }
  .jc-play-info__episode {
    flex: 0 0 auto;
    max-width: 50%;
    margin-left: 0;
  }
  .jc-play-info:has(.jc-play-toolbar--main) .jc-play-info__tags {
    grid-area: 2 / 1 / 3 / -1;
  }
  .jc-play-info:has(.jc-play-toolbar--main) .jc-play-toolbar--main {
    grid-area: 1 / 2;
  }
}

/* 自动连播开关激活态 */
.jc-toggle--on {
  color: var(--jc-brand-primary) !important;
  border-color: var(--jc-brand-primary) !important;
}

/* 主体栅格：移动 / 平板 单列；桌面 1024+ 双列 */
/* 标题旁"查看完整介绍"链接 */
.jc-play-info__detail-link {
  display: inline-flex;
  align-items: center;
  color: var(--jc-text-link);
  font-size: var(--jc-fs-xs);
  text-decoration: none;
  padding: 2px 8px;
  border-radius: var(--jc-radius-sm);
  transition: color var(--jc-dur-fast) var(--jc-ease-standard);
}
.jc-play-info__detail-link:hover,
.jc-play-info__detail-link:focus-visible {
  color: var(--jc-text-link-hover);
  background-color: var(--jc-brand-cyan-soft);
  outline: none;
}

/* ===== 播放页操作工具条 (A: PC/移动单排分组) ===== */
.jc-play-toolbar {
  display: flex;
  align-items: center;
  gap: var(--jc-space-3);
  flex-wrap: wrap;
  /* 操作按钮整体靠右 */
  justify-content: flex-end;
}
/* 按钮宽度随文字自适应 + 内边距更小 */
.jc-play-toolbar :deep(.jc-btn) {
  width: auto;
  flex: 0 0 auto;
  padding-inline: var(--jc-space-3);
}
/* 收藏: 纯图标 → 收成正方形命中区(状态由空心/实心星 + 品牌色区分) */
.jc-play-toolbar :deep(.jc-btn.jc-pt-fav) {
  width: 32px;
  padding-inline: 0;
  gap: 0;
}
.jc-pt-group {
  display: flex;
  align-items: center;
  gap: var(--jc-space-2);
  flex-wrap: wrap;
}
/* "更多操作" 下拉 */
.jc-pt-more {
  position: relative;
}
/* 透明全屏遮罩: 点击空白关闭下拉 (开关项不自关, 故需此兜底) */
.jc-pt-more__backdrop {
  position: fixed;
  inset: 0;
  z-index: calc(var(--jc-z-dropdown) - 1);
}
.jc-pt-more__panel {
  position: absolute;
  top: calc(100% + 6px);
  right: 0;
  z-index: var(--jc-z-dropdown);
  min-width: 184px;
  padding: var(--jc-space-2);
  background-color: var(--jc-bg-surface);
  border: 1px solid var(--jc-border-subtle);
  border-radius: var(--jc-radius-md);
  box-shadow: var(--jc-shadow-lg);
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.jc-pt-more__item {
  display: flex;
  align-items: center;
  gap: var(--jc-space-2);
  width: 100%;
  padding: var(--jc-space-2) var(--jc-space-3);
  background: transparent;
  border: none;
  border-radius: var(--jc-radius-sm);
  color: var(--jc-text-secondary);
  font-size: var(--jc-fs-sm);
  cursor: pointer;
  text-align: left;
  transition: background-color var(--jc-dur-fast) var(--jc-ease-standard);
}
/* 文字占满中间, 把图标推到最右 */
.jc-pt-more__item-label {
  flex: 1 1 auto;
}
.jc-pt-more__item:hover,
.jc-pt-more__item:focus-visible {
  background-color: var(--jc-bg-hover);
  color: var(--jc-text-primary);
  outline: none;
}
.jc-pt-more__item.is-loading {
  opacity: 0.6;
  pointer-events: none;
}

.jc-play-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--jc-space-6);
}

/* 大屏: 左视频/影片信息, 右选集。
 * 选集栏用「绝对定位 + 栅格定位」放进第 2 列: 它不进流 → 不参与行高计算,
 * 因此高度严格等于左列高度(播放器 + 影片信息), 集数再多也不会把整行撑高、
 * 拖到左列下方去; 超出部分由集网格内部纵向滚动消化。
 * 面板自身仍 sticky: 左列比视口高时(超大屏/矮窗口)整块保持可见, 高度上限取二者较小值。 */
@media (min-width: 1024px) {
  .jc-play-grid {
    grid-template-columns: minmax(0, 2.6fr) minmax(300px, 1fr);
    align-items: start;
    /* 绝对定位的选集栏以本容器为包含块, 才能用 grid-column/row 定位到第 2 列 */
    position: relative;
  }
  .jc-play-grid__aside {
    /* 绝对定位的栅格子项: 第 2 列 × 第 1 行, 四边贴合该栅格区域(宽=右栏宽, 高=左列高) */
    position: absolute;
    grid-column: 2;
    grid-row: 1;
    inset: 0;
    min-width: 0;
    min-height: 0;
  }
  .jc-play-grid__aside-inner {
    /* sticky: 随页面滚动停在视口上方; 高度 = 左列高度, 但不超过视口可用高 */
    position: sticky;
    top: var(--jc-space-6);
    height: 100%;
    max-height: calc(100vh - var(--jc-space-6) * 2);
    display: flex;
    flex-direction: column;
    min-height: 0;
    overflow: hidden;
  }
  .jc-play-grid__aside :deep(.jc-episodes) {
    height: 100%;
    min-height: 0;
  }
  /* 两层 tab(播放源条 + 集数分段)固定, 不进滚动区 */
  .jc-play-grid__aside :deep(.jc-source-bar),
  .jc-play-grid__aside :deep(.jc-episode-segments) {
    flex: 0 0 auto;
  }
  /* 选源条内的横向滚动容器必须可收缩(否则 flex:0 0 auto 会让它撑满溢出被 aside 裁掉,
     最右的源滚不到). 由其自身 min-width:0 + overflow-x:auto 接管内部横向滚动 */
  .jc-play-grid__aside :deep(.jc-source-tabs) {
    flex: 1 1 0;
    min-width: 0;
  }
  /* 集网格: 占满剩余高度 + 纵向滚动 + 滚轮顺畅. 右侧窄栏每行 2 个(用户指定), 细滚动条.
     特异性须高于 EpisodeTabs 自带的自适应列数规则, 否则会被它反超 */
  .jc-play-grid__aside :deep(.jc-episode-grid) {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    flex: 1 1 auto;
    min-height: 0;
    overflow-y: auto;
    /* clip 另一轴, 避免 CSS 规范把 overflow-y 强制成 auto 造成嵌套滚动 */
  overflow-x: clip;
  align-content: start;
  padding-right: var(--jc-space-1);
  /* 滚动条与滚动链统一由 .jc-scrollauto + .jc-scroll-y（EpisodeTabs 挂在网格上）接管：
     静止隐藏 / 滚动显细条 / **可滚时才锁纵向滚动链**。
     原先这里写死的 `overscroll-behavior: contain` 会在网格无可滚内容时把滚轮整个吃掉
     （实测：鼠标在其上滚，内层不动、外层也不动）—— 2026-11-06 移除。 */
  }
  /* 短名紧凑：右栏默认 2 列 → 折半 4 列 */
  .jc-play-grid__aside :deep(.jc-episode-grid--compact) {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}

@media (min-width: 1920px) {
  /* 2026-12-29 用户：页面加宽、右栏（选集栏）宽度不变。
     容器 1520 及以下仍用 2.6fr/1fr（1500 下右栏算出来正好 393）；超过 1520（容器 1720/1920）
     才改成固定 393px，多出来的宽度全给左列（播放器 + 影片信息）。 */
  .jc-play-grid {
    grid-template-columns: minmax(0, 1fr) 393px;
  }
}

.jc-play-grid__main {
  min-width: 0;
}
.jc-play-grid__aside {
  min-width: 0;
}

.jc-play-synopsis {
  background-color: var(--jc-bg-surface);
  border-radius: var(--jc-radius-md);
  padding: var(--jc-space-4);
}

/* ArtPlayer 皮肤: 官方 CSS 变量接入主题色/进度条配色, 其余沿用 ArtPlayer 默认外观 */
:deep(.art-video-player) {
  --art-theme: var(--jc-brand-primary);
  --art-loaded-color: var(--jc-text-on-media-4);
}
:deep(video) {
  outline: none !important;
}
/* 居中播放按钮(art-state, 暂停时显示/点击播放): 加投影保证亮画面可辨识 */
:deep(.art-state) {
  color: var(--jc-text-on-media);
  filter: drop-shadow(0 1px 6px var(--jc-shadow-tint));
}
/* loading 期隐藏居中播放按钮: 与 loading 遮罩的 spinner 双圆圈叠显不美观
   (loading 结束后自动恢复) */
.jc-player-wrap[data-loading='1'] :deep(.art-state) {
  display: none;
}
/* ArtPlayer 自带 loading spinner 与我们自己的 jc-player-loading(带文案/阻塞态)重复, 隐藏 */
:deep(.art-loading) {
  display: none !important;
}

/* I-017: 广告过滤结果角标(播放器右上角, 常驻不遮操作)
   top 加 safe-area: 全屏时移动端可能出现状态栏, 顶部留出空隙; 与左上角标题同基线对齐 */
.jc-player-adtag {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 999px;
  background-color: var(--jc-scrim);
  backdrop-filter: blur(4px);
  color: var(--jc-text-on-media);
  font-size: var(--jc-fs-xs);
  line-height: 1;
  pointer-events: none;
  white-space: nowrap;
}
.jc-player-adtag::before {
  content: '';
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background-color: var(--jc-success);
  box-shadow: 0 0 6px var(--jc-success);
}
/* I-017 角标配色: filtered/clean=绿(默认), off/unsupported/failed/nosupport=灰, proxy/filtering=蓝(处理中) */
.jc-player-adtag[data-kind='off']::before,
.jc-player-adtag[data-kind='unsupported']::before,
.jc-player-adtag[data-kind='failed']::before,
.jc-player-adtag[data-kind='nosupport']::before {
  background-color: var(--jc-text-muted);
  box-shadow: none;
}
.jc-player-adtag[data-kind='proxy']::before,
.jc-player-adtag[data-kind='filtering']::before {
  background-color: var(--jc-info);
  box-shadow: 0 0 6px var(--jc-info);
}

/* 右上角角标组(广告过滤 + 分辨率): absolute 定位于播放器右上角, 内部 flex 同行, 间距 8px
   z-index 55: ArtPlayer 居中状态层(mask)是 50, 角标需在其上、控制条(.art-bottom 60)之下 */
.jc-player-badges {
  position: absolute;
  top: calc(env(safe-area-inset-top, 0px) + 10px);
  right: var(--jc-space-2);
  z-index: 55;
  display: flex;
  align-items: center;
  gap: 8px;
  pointer-events: none;
}

/* 分辨率打标(广告角标右侧, 同行): 同款玻璃胶囊, 反映当前实际画质 */
.jc-player-res {
  display: inline-flex;
  align-items: center;
  padding: 4px 10px;
  border-radius: 999px;
  background-color: var(--jc-scrim);
  backdrop-filter: blur(4px);
  color: var(--jc-text-on-media);
  font-size: var(--jc-fs-xs);
  line-height: 1;
  pointer-events: none;
  white-space: nowrap;
}

/* 全屏左上角标题(影片名 · 集名): 与右上角广告角标同 top 基线且同高(20px) → 垂直中心线对齐;
   字号比角标(fs-xs)大一号(fs-sm); top 含 safe-area 避开状态栏; 显隐由模板 v-if 跟随控制条,
   此处仅做淡入过渡。 */
.jc-player-title {
  position: absolute;
  top: calc(env(safe-area-inset-top, 0px) + 10px);
  left: var(--jc-space-3, 12px);
  z-index: 55;
  display: flex;
  align-items: center;
  height: 20px;
  /* A1-2: 显式让位右上角标组(390px 全屏下 68% 会与角标相接) */
  max-width: calc(100% - 220px);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: var(--jc-fs-sm);
  font-weight: 600;
  color: var(--jc-text-on-media);
  text-shadow: 0 1px 4px var(--jc-shadow-tint-strong), 0 0 2px var(--jc-shadow-tint-strong);
  pointer-events: none;
  animation: jc-player-title-in 0.25s ease;
}
@keyframes jc-player-title-in {
  from {
    opacity: 0;
  }
  to {
    opacity: 1;
  }
}

/* 控制条自定义按钮(下一集): nextTV 同款样式 + ArtPlayer art-icon 标准尺寸。
 * 弹幕开关/设置按钮已由 artplayer-plugin-danmuku 原生提供(apd-toggle/apd-config),
 * hover 微变色(opacity .75→1 + 图标 scale)走 ArtPlayer/插件内置效果, 与 nextTV 完全一致。 */
:deep(.art-control-next-episode) {
  /* 容器: 沿用 ArtPlayer 默认 --art-control-height(46px), hover 时恢复全 opacity */
  cursor: pointer;
  opacity: var(--art-control-opacity, .75);
  transition: opacity var(--art-transition-duration, .2s) ease;
}
:deep(.art-control-next-episode:hover),
:deep(.art-control-next-episode:focus-visible) {
  opacity: 1;
}
/* 按钮内的 art-icon 图标: 尺寸与 ArtPlayer 内置图标(--art-control-icon-size)保持一致,
 * hover 微放大与内置按钮同款(scale var(--art-control-icon-scale)) */
:deep(.art-control-next-episode .art-icon) {
  height: var(--art-control-icon-size, 36px);
  width: var(--art-control-icon-size, 36px);
  transition: transform var(--art-transition-duration, .2s) ease;
}
:deep(.art-control-next-episode:hover .art-icon) {
  transform: scale(var(--art-control-icon-scale, 1.1));
}
/* 下一集(左置): 与播放按钮间隔, 大屏加大 */
:deep(.art-control-next-episode) {
  margin-right: 4px;
}
/* 移动端: 非全屏隐藏「下一集」(用户要求 A1); 原生全屏时 $player 带 .art-fullscreen 恢复显示。
 * !important 必须: ArtPlayer 的 .art-control{display:flex} 是运行时后注入 \3c style>, 同特异性会反超本文件的打包 CSS。 */
.jc-player--mobile :deep(.art-control-next-episode) {
  display: none !important;
}
.jc-player--mobile :deep(.art-video-player.art-fullscreen) .art-control-next-episode {
  display: flex !important;
}

/* 移动端：标题块换行 + 按钮组靠右 */
@media (max-width: 767px) {
  .jc-play-info {
    align-items: flex-start;
  }
  /* 主按钮行高度交给档位(size="lg" → 移动端 --jc-ctrl-h-lg = 32)；
   * 原 A5-17 写死 min-height:44 会把 lg 顶回 44 —— 2026-11-06 用户据此提问, 故移除。
   * 触控目标由 BaseButton 自带 .jc-btn::after 热区补足(32 + 2×4px = 40, 相邻 8px 间距不重叠)。
   * 「更多」菜单里的行是列表行（非工具栏按钮），保留 44 行高。 */
  .jc-pt-more__item {
    min-height: 44px;
  }
}

/* 片头/片尾时长控件缩小一档（2026-11-25 用户要求）。
   ⚠️ 必须放在 scoped 块：:deep() 在非 scoped 的 \3c style> 里是无效语法，整条规则会被丢弃。 */
.jc-player-wrap :deep(.jc-skip-num) {
  gap: 2px;
}
.jc-player-wrap :deep(.jc-skip-num__btn) {
  width: 18px;
  height: 18px;
  min-width: 18px;
  font-size: 11px;
  line-height: 1;
}
.jc-player-wrap :deep(.jc-skip-num__input) {
  width: 34px;
  height: 18px;
  font-size: 11px;
  line-height: 18px;
  padding: 0 2px;
}

/* 长按快进的浮标（元素由 JS 动态创建，故必须用 :deep 才能命中） */
.jc-player-wrap :deep(.jc-seek-marker) {
  position: absolute;
  bottom: 58px;
  transform: translateX(-50%);
  padding: 2px 8px;
  border-radius: var(--jc-radius-sm);
  background: var(--jc-scrim-strong);
  color: var(--jc-on-accent);
  font-size: 12px;
  line-height: 18px;
  white-space: nowrap;
  pointer-events: none;
  display: none;
  z-index: 60;
}
</style>

<style>
/* 只灭鼠标点击落下的 :focus 焦点框; :focus-visible(键盘 Tab)保留
   —— WCAG 2.4.7 焦点可见性(此前连键盘焦点环一起灭, 键盘用户在工具条/菜单里丢失位置)。 */
.jc-play-view button:focus:not(:focus-visible),
.jc-play-view .art-video-player .art-control:focus:not(:focus-visible) {
  outline: none;
  box-shadow: none;
}

/* ============ 跳过设置弹窗: 启用跳过总开关 ============ */
/* 轨道/滑块样式已随 W1a 收敛进 BaseSwitch(size=sm, 值不变) */
.jc-skip-switch {
  display: flex;
  align-items: center;
  gap: var(--jc-space-3);
  width: 100%;
  padding: var(--jc-space-2) var(--jc-space-3);
  background-color: var(--jc-bg-elevated);
  border: 1px solid var(--jc-border-default);
  border-radius: var(--jc-radius-md);
  cursor: pointer;
  transition: border-color var(--jc-dur-fast) var(--jc-ease-standard);
}
.jc-skip-switch__label {
  font-size: var(--jc-fs-sm);
  color: var(--jc-text-primary);
}
.jc-skip-switch__state {
  margin-left: auto;
  font-size: var(--jc-fs-xs);
  color: var(--jc-text-secondary);
}
/* 倍速/设置面板由 ArtPlayer settings 组件提供, 默认样式已适配触屏, 不再特调 */

/* ===== 「选集」控件按钮：仅**真全屏**显示（2026-11-06 修「非全屏也有选集按钮」）=====
 * 为什么原来会漏：旧规则是作用域祖先选择器 `.jc-player .art-control-episode-picker`。
 *   artplayer 的**网页全屏**（`fullscreenWebInBody` 默认 true）会把整个 `.art-video-player`
 *   搬进 `<body>`（退出时再搬回）—— 那一刻所有 `.jc-player …` 祖先选择器全部失效，
 *   按钮退回 artplayer 自带的 `.art-controls .art-control{display:flex}`，于是在
 *   「看着像非全屏」的网页全屏里、以及进出网页全屏的瞬间露了出来。
 * 改法：只看**播放器元素自身的类**，不再依赖祖先链（元素搬到 <body> 也照样命中）。
 *   仅**非全屏**时才隐藏 —— 网页全屏（`.art-fullscreen-web`）与真全屏一样保留显示
 *   （用户 2026-11-06 明确：网页全屏要保留选集入口）。
 * 特异性 (0,4,0) 高于 artplayer 的 `.art-controls .art-control` (0,2,0)，无需 !important。 */
.art-video-player:not(.art-fullscreen):not(.art-fullscreen-web) .art-control-episode-picker {
  display: none;
}


</style>
