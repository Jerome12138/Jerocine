import {
  computed,
  onScopeDispose,
  ref,
  shallowRef,
  watch,
  type ComputedRef,
  type Ref,
  type ShallowRef
} from 'vue'
import Artplayer from 'artplayer'
import artplayerPluginDanmuku, { type Option as DanmukuOption } from 'artplayer-plugin-danmuku'
import Hls from 'hls.js'
import { isFlvUrl } from '@/utils/live'
import { useWebSettings } from './useWebSettings'
import { createSegmentPrefetcher } from './segmentPrefetch'

/**
 * ArtPlayer + hls.js 播放器 composable（2026-10-30 由 video.js/VHS 迁移）。
 *
 * 设计要点：
 * - 实例存 shallowRef，避免被 Vue 反应式深包裹（播放器内部状态多，深包裹会爆栈/性能问题）
 * - 切换 src 不重建 player：blob/直链统一走 load()（art.type + art.url），customType 按
 *   type 分发到 hls.js 加载；mp4 等直链由 ArtPlayer 直接 $video.src
 * - 暴露 play / pause / seek / setVolume / on / off / dispose 等命令式 API（与旧 video.js 版
 *   接口一致，调用方 PlayView/useDanmaku/usePlayerGestures 只换底层实现不换契约）
 * - 不在内部触发 router 跳转 / toast，由调用方决定
 *
 * 使用：
 *   const containerEl = ref<HTMLDivElement | null>(null)
 *   const { player, ready, init, dispose, play, pause, seek, setVolume, on } = usePlayer({...})
 *   onMounted(() => init(containerEl.value!))
 */

export interface UsePlayerOptions {
  /** 播放源 url（响应式） */
  src: Ref<string> | string
  /** 视频 mime 类型，例 'application/x-mpegURL'（blob 清单无扩展名，靠它判定走 hls.js） */
  type?: Ref<string | undefined> | string
  /** 海报 */
  poster?: Ref<string | undefined> | string
  /** 自动播放（用户已交互过的场景） */
  autoplay?: boolean
  /** 默认音量 0–1 */
  volume?: number
  /** 倍速可选项 */
  playbackRates?: number[]
  /** 是否使用循环 */
  loop?: boolean
  /**
   * 直播模式: ArtPlayer isLive（隐藏进度条/时长, 显示 LIVE 标识）,
   * hls.js 按直播清单自驱跟随。直播页专用。
   */
  isLive?: boolean
  /**
   * preload 策略 (HTMLMediaElement.preload):
   *  - 'none'      不预加载, play() 才拉数据. 极弱网用.
   *  - 'metadata' (默认) 仅拉时长 + 起播分片元数据. 弱网友好.
   *  - 'auto'      让浏览器自由预加载. 强网且首屏立刻播时用.
   *
   * 旧默认是 'auto', 在弱网下会强占带宽, 首屏比 'metadata' 慢 30-50%.
   */
  preload?: 'none' | 'metadata' | 'auto'
  /**
   * 控制条「下一集」按钮(可选, I-018):
   * 提供后会在控制条播放按钮右侧注册一个常驻图标按钮(nextTV 同款 skip-next SVG),
   * 点击触发 onClick。是否真的存在下一集由回调自行判断(如 PlayView.playNext 内部已 guard hasNext)。
   * 移动端不传此项(用户要求: 移动端非全屏不放下一集按钮)。
   */
  nextEpisode?: { onClick: () => void }
  /**
   * 控制条「选集」按钮(可选, 方案 §C7 全屏选集):
   * 提供后在控制条**右侧区**注册一个列表图标按钮(与 next-episode 同范式), 点击触发 open ——
   * 调用方 PlayView 借此打开 Teleport 进 art 根的全屏选集面板(复用 EpisodeTabs)。
   * 控件本体恒注册(构造期不知道全屏态); 非全屏时由 PlayView 样式按 art 根的
   * art-fullscreen / art-fullscreen-web 类隐藏(.jc-player 内 :deep 规则)。
   */
  episodePicker?: { open: () => void; shouldMount?: () => boolean }
  /**
   * artplayer-plugin-danmuku 插件配置(可选, nextTV 同款引擎):
   * 传入后注册插件 —— 控制条中部自带「弹幕开关」(apd-toggle) +「弹幕设置」(apd-config-panel:
   * 类型屏蔽/防重叠/透明度/显示区域/字号/速度), UI 与 nextTV 完全一致。
   * 数据装载/开关持久化由 useDanmaku 负责, 此处只透传初始 option。
   */
  danmuku?: DanmukuOption
  /**
   * ArtPlayer 原生设置面板(settings 齿轮)自定义项(可选, nextTV 同款范式):
   * 透传给 ArtPlayer 的 settings 配置 —— 弹幕开关/过滤广告/自动连播等开关项
   * 全部收进播放器自带显示设置面板, 控制条不放自建齿轮按钮。
   * 注意: 仅非直播模式生效(setting 面板直播模式隐藏)。
   */
  settings?: Artplayer['option']['settings']
  /**
   * 弱网模式. 开启后(hls.js 配置):
   *  - 初始带宽估算 800kbps (默认 2Mbps), ABR 从低码率起步
   *  - 目标缓冲 25s (默认 40s), 起播更快
   *  - 复用 localStorage 上次的带宽估算(hls.bandwidthEstimate), 二次播放更聪明
   */
  lowBandwidth?: boolean
  /**
   * 移动端标志: true 时自动隐藏画中画(PIP)和网页全屏按钮
   * (移动端屏幕小、操作习惯不同, 这两个功能极少使用且占用控制条空间)。
   */
  isMobile?: boolean
  /**
   * 预取路数（响应式覆盖，2026-12-28）。不传 = 按缓冲档位查 PREFETCH_LANES_BY_TIER。
   * 播放页「卡顿自动并行缓冲」用它临时把路数抬到 2 路（见 utils/stallEscalation）。
   * 传了它以后，档位本身的 hls 缓冲深度仍随 bufferTier 变，只是预取路数改由调用方决定。
   */
  prefetchLanes?: Ref<number> | number
}

export type PlayerEventName =
  | 'ready'
  | 'play'
  | 'pause'
  | 'playing'
  | 'ended'
  | 'timeupdate'
  | 'seeked'
  | 'error'
  | 'loadedmetadata'
  | 'volumechange'
  | 'waiting'
  | 'canplay'
  | 'fullscreenchange'
  | 'fullscreenwebchange'
  | 'useractive'
  | 'userinactive'

export interface UsePlayerReturn {
  /** ArtPlayer 实例（ready 之前为 null） */
  player: ShallowRef<Artplayer | null>
  /** 是否已 ready */
  ready: Ref<boolean>
  /** 当前播放进度（秒） */
  currentTime: Ref<number>
  /** 视频总时长 */
  duration: Ref<number>
  /** 是否处于播放中 */
  paused: Ref<boolean>
  /** 是否正在缓冲(首帧可播前的等待态, 用于展示 loading) */
  buffering: Ref<boolean>
  /** 视频实际分辨率(像素宽高; loadedmetadata/码率切换后更新, 未就绪为 null) */
  videoSize: Ref<{ width: number; height: number } | null>
  /** 是否处于错误态 */
  errored: ComputedRef<boolean>
  /** 创建并挂载到目标容器元素 */
  init: (el: HTMLElement) => void
  /** 销毁实例 */
  dispose: () => void
  play: () => Promise<void> | void
  pause: () => void
  /** 跳转到指定秒数 */
  seek: (seconds: number) => void
  /** 相对快进/快退（秒） */
  seekBy: (delta: number) => void
  /** 0–1 */
  setVolume: (v: number) => void
  /** 装载新源(不重建实例): m3u8/blob → hls.js, 其它直链 → 原生 video.src */
  load: (url: string, type?: string) => void
  /** 进入临时倍速(手势长按等场景): 直接生效, 不写持久化缓存 */
  enterTempRate: (rate: number) => void
  /** 退出临时倍速, 恢复进入前档位 */
  exitTempRate: () => void
  /** 注册事件，返回取消函数 */
  on: (event: PlayerEventName, fn: (...args: unknown[]) => void) => () => void
  /** 直接 off（与 on 配合） */
  off: (event: PlayerEventName, fn: (...args: unknown[]) => void) => void
  /**
   * 外部同步原生 settings 面板开关项状态(弹幕开关/过滤广告/自动连播):
   * 调用方在 danmakuEnabled/adFilter/autoPlayNext 等状态变化后触发,
   * 内部通过 ArtPlayer `setting.update({name,switch,tooltip})` 刷新面板对应项。
   * name 必须与构造时 settings 数组中同名项一致(详见 PlayView settings 配置)。
   */
  updateSettings: (item: { name: string; switch?: boolean; tooltip?: string }) => void
}

function unwrap<T>(v: Ref<T> | T): T {
  return (v && typeof v === 'object' && 'value' in (v as object))
    ? (v as Ref<T>).value
    : (v as T)
}

/* ============ 倍速本地缓存 (I-019) ============ */

const PLAYBACK_RATE_LS_KEY = 'jc-playback-rate'

/**
 * 读取上次保存的倍速; 仅接受当前播放器支持的档位, 非法/隐私模式返回 null。
 *
 * 1.25 → 1.3 的一次性迁移：档位表里原本是 1.25（面板显示成「1.3」），现在统一成真 1.3。
 * 老用户存的 1.25 不在新档位表里，若不迁移会被判非法、倍速**突然掉回 1 倍速**，
 * 用户会以为自己的设置丢了。他当初看到的就是 1.3，映射到 1.3 才符合预期。
 */
function readSavedPlaybackRate(validRates: number[]): number | null {
  try {
    const raw = localStorage.getItem(PLAYBACK_RATE_LS_KEY)
    if (!raw) return null
    let v = Number(raw)
    if (!Number.isFinite(v)) return null
    if (v === 1.25 && validRates.includes(1.3)) v = 1.3
    return validRates.includes(v) ? v : null
  } catch {
    return null
  }
}

/** 清除倍速记录（回到 1 倍速 = 恢复默认，必须忘掉旧值，否则下次进页面又被恢复）。 */
function clearPlaybackRate(): void {
  try {
    localStorage.removeItem(PLAYBACK_RATE_LS_KEY)
  } catch {
    /* 隐私模式忽略 */
  }
}

/** 持久化倍速(隐私模式静默忽略)。 */
function savePlaybackRate(v: number): void {
  try {
    localStorage.setItem(PLAYBACK_RATE_LS_KEY, String(v))
  } catch {
    /* 隐私模式忽略 */
  }
}

/* ============ hls.js 带宽估算持久化(等价 VHS useBandwidthFromLocalStorage) ============ */

const HLS_BW_LS_KEY = 'jc-hls-bandwidth-estimate'

function readSavedBandwidth(): number | null {
  try {
    const raw = localStorage.getItem(HLS_BW_LS_KEY)
    if (!raw) return null
    const v = Number(raw)
    // 5kbps ~ 100Mbps 的合理区间外视为脏数据丢弃
    return Number.isFinite(v) && v >= 5_000 && v <= 100_000_000 ? v : null
  } catch {
    return null
  }
}

function saveBandwidth(v: number): void {
  try {
    if (Number.isFinite(v) && v > 0) localStorage.setItem(HLS_BW_LS_KEY, String(Math.round(v)))
  } catch {
    /* 隐私模式忽略 */
  }
}

/* ============ 播放器右上角控制条自定义按钮 ============ */

/** 当前实例的点击回调(模块级单例: 一页一个 player, init 时注入, dispose 时清空)。 */
let nextEpisodeHandler: (() => void) | null = null
/** 「选集」控件回调单例(方案 §C7, 与 nextEpisodeHandler 同范式: init 注入 / dispose 清空)。 */
let episodePickerHandler: (() => void) | null = null

/** 下一集图标 SVG(nextTV usePlayer.js 原样拷贝, skip-next) */
export const NEXTTV_NEXT_EPISODE_SVG =
  '<svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z"/></svg>'
/** 选集列表图标 SVG(方案 §C7; nextTV 无此图标, 按 nextTV 图标写法自绘: Material playlist-play,
 *  22x22 viewBox 24 fill currentColor —— 三行列表 + 播放三角, 语义"剧集列表") */
export const NEXTTV_EPISODE_LIST_SVG =
  '<svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M19 9H3v2h16V9zM3 5h16v2H3V5zm0 8h8v2H3v-2zm12 0v6l4.5-3-4.5-3z"/></svg>'
/** 弹幕图标 SVG(nextTV settings 面板"弹幕"项原样拷贝: 圆角矩形+弹幕行) */
export const NEXTTV_DANMAKU_SVG =
  '<svg width="22" height="22" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg"><path d="M20 4H4C2.9 4 2 4.9 2 6V18C2 19.1 2.9 20 4 20H20C21.1 20 22 19.1 22 18V6C22 4.9 21.1 4 20 4ZM5 8H11V10H5V8ZM5 12H9V14H5V12ZM19 16H5V14H13V16H19ZM19 12H11V10H19V12ZM19 8H13V10H19V8Z" fill="currentColor"/></svg>'
/** 去广告图标 SVG(nextTV settings 面板"去广告"项原样拷贝: AD 文字) */
export const NEXTTV_AD_SVG =
  '<svg width="22" height="22" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg"><text x="50%" y="50%" font-size="14" font-weight="bold" text-anchor="middle" dominant-baseline="middle" fill="currentColor">AD</text></svg>'
/** 自动连播图标 SVG(nextTV 无此项, 按 nextTV 图标写法自绘: 圆环+播放三角) */
export const NEXTTV_AUTOPLAY_SVG =
  '<svg width="22" height="22" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg"><path d="M12 20C16.4 20 20 16.4 20 12C20 7.6 16.4 4 12 4C7.6 4 4 7.6 4 12C4 16.4 7.6 20 12 20ZM12 22C6.5 22 2 17.5 2 12C2 6.5 6.5 2 12 2C17.5 2 22 6.5 22 12C22 17.5 17.5 22 12 22ZM10.1 7.5L16.5 12L10.1 16.5V7.5Z" fill="currentColor"/></svg>'
/** 自动并行缓冲图标 SVG（自绘：两路并行推进的条） */
export const NEXTTV_PARALLEL_SVG =
  '<svg width="22" height="22" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg"><path d="M3 6h8v3.5H3V6ZM3 14.5h5V18H3v-3.5ZM14 6h7v3.5h-7V6ZM11 14.5h10V18H11v-3.5Z" fill="currentColor"/></svg>'

/** 创建「下一集」图标按钮内容节点(nextTV 原样 SVG 字符串 → DOM)。 */
function buildNextEpisodeButton(): HTMLElement {
  return svgStringToNode(NEXTTV_NEXT_EPISODE_SVG)
}

/** 创建「选集」列表图标按钮内容节点(方案 §C7, 同 .art-icon 包裹范式)。
 *  打上 `data-jc-episode-picker` 标记：供 PlayView 的「点外关闭」**精确**排除本按钮
 *  （artplayer 的控件 DOM 只有 `.art-control` 类、不带 name，只能靠自标记区分）。 */
function buildEpisodePickerButton(): HTMLElement {
  const node = svgStringToNode(NEXTTV_EPISODE_LIST_SVG)
  node.setAttribute('data-jc-episode-picker', '')
  return node
}

/** SVG 字符串 → DOM 节点(nextTV 图标写法: 22x22 viewBox 24 fill currentColor)。
 * 外层包裹 .art-icon div: 与 ArtPlayer 内置按钮一致, 自动享受 --art-control-icon-size
 * 缩放到 ArtPlayer 控制的 icon 尺寸, 并继承 art-icon hover scale 效果。 */
function svgStringToNode(svgStr: string): HTMLElement {
  const wrapper = document.createElement('i')
  wrapper.className = 'art-icon'
  const template = document.createElement('template')
  template.innerHTML = svgStr.trim()
  const node = template.content.firstElementChild
  if (!node) throw new Error('invalid svg string')
  node.setAttribute('aria-hidden', 'true')
  wrapper.appendChild(node)
  return wrapper as HTMLElement
}

/** 模块级一次性开关: ArtPlayer 全局行为收敛(右键菜单/版本日志/内建重连与旧 video.js 行为对齐)。 */
let globalTuned = false
function tuneGlobals(): void {
  if (globalTuned) return
  globalTuned = true
  Artplayer.LOG_VERSION = false
  Artplayer.CONTEXTMENU = false
  // 关闭 ArtPlayer 内建 video:error 自动重连(1s×5 次): 恢复权完全交给上层
  // PlayView 的重试/换源链路; 且 hls.js 路径不写 video.src, 内建重连的 option.url
  // 对 blob 源是陈旧值, 双轨重连会互相打架
  Artplayer.RECONNECT_TIME_MAX = 0
}

/* ============ 对外事件名 → ArtPlayer 事件名映射 ============
 * ArtPlayer 对 <video> 原生事件只发 `video:` 前缀版(从不发裸名),
 * 全屏是 'fullscreen'(非 'fullscreenchange'), 控制条显隐是 'control'(state 参数)。 */
function mapArtEvent(event: PlayerEventName): string | null {
  switch (event) {
    case 'ready':
      return 'ready'
    case 'play':
    case 'pause':
    case 'playing':
    case 'ended':
    case 'timeupdate':
    case 'seeked':
    case 'loadedmetadata':
    case 'volumechange':
    case 'waiting':
    case 'canplay':
      return `video:${event}`
    case 'fullscreenchange':
      return 'fullscreen'
    // 网页全屏(桌面, 补 §C7 缺口): art 事件名 'fullscreenWeb'(setter 内 emit, 见 artplayer dist
    // def(art,'fullscreenWeb')), 布尔 state 直通
    case 'fullscreenwebchange':
      return 'fullscreenWeb'
    case 'useractive':
    case 'userinactive':
      return 'control'
    case 'error':
      return null // 手动分发(见 fireErrorListeners), 不挂实例
  }
}

/** 外部事件订阅条目: fn 为调用方函数, wrapped 为实际挂到 art 的(可能包装的)函数,
 *  供 off() 对称解绑。wrapped 用 never[] 参数以同时兼容直通 fn 与 'control' 状态包装。 */
interface PlayerListener {
  event: PlayerEventName
  fn: (...args: unknown[]) => void
  wrapped?: (...args: never[]) => void
}

const { bufferTier } = useWebSettings()

/** 缓冲档位 → 预取路数。索引即档位：0 省流 / 1 标准 1 路 / 2 流畅 2 路 / 3 极致 4 路。
 *
 * 2026-12-15：名字从「并发」改为「路」——对用户来说「2 路预取」比「并发2」更直白（用户定）。
 * **标准档也有 1 路**：它是默认档位（`useWebSettings` 默认 1），若为 0 则绝大多数用户
 * 根本用不上预取 —— 功能对默认用户无效（2026-12-15 用户指出）。
 * 这张表是**为兑现 UI 文案而存在**：`PlayView` 的 `BUFFER_PRESETS` 一直写着
 * 「流畅·并发2 / 极致·并发4」，但本模块此前只传 `ahead`、`maxInflight` 用零件默认值
 * ⇒ 「极致·4 路」从未生效。改这里必须同步改文案（有测试锁住）。 */
export const PREFETCH_LANES_BY_TIER = [0, 1, 2, 4] as const

/** 每路预取覆盖的秒数：单路 60 s ⇒ 2 路 120 s / 4 路 240 s（2026-12-15 用户定）。
 *
 * 深度不再写死成片数 —— 实际深度 =路数 × 60 s ÷ 平均分片时长。
 * 并发越多铺得越远：并发快才来得及把远端备好；单路铺太长反而每片都下不完。 */
export const SECONDS_PER_LANE = 60

/** 取预取路数；越界档位回 0（不预取，保守） */
export function prefetchLanesFor(tier: number): number {
  return PREFETCH_LANES_BY_TIER[tier] ?? 0
}

export function usePlayer(opts: UsePlayerOptions): UsePlayerReturn {
  tuneGlobals()

  const player = shallowRef<Artplayer | null>(null)
  const ready = ref(false)
  const currentTime = ref(0)
  const duration = ref(0)
  const paused = ref(true)
  /** 是否正在缓冲(点击播放后到首帧可播之间的等待态) */
  const buffering = ref(false)
  const errorMessage = ref('')

  const errored = computed(() => errorMessage.value.length > 0)

  /** 视频实际分辨率(像素宽高)。loadedmetadata 拿初始值; hls.js 码率切换(LEVEL_SWITCHED)
   *  与窗口 resize 后重读, 实时反映当前画质。读取失败防御性跳过(null 直到可读)。 */
  const videoSize = ref<{ width: number; height: number } | null>(null)

  /** 外部事件订阅(持久): player 重建(dispose→init)后统一重挂。
   *  曾用一次性 pendingListeners + dispose 清空 —— 旧 player 销毁后弹幕层等外部
   *  订阅全部蒸发且不再重挂(线上实测: timeupdate 链断, 弹幕静止, 2026-10-26)。 */
  const listenerRegistry: PlayerListener[] = []

  /** error 特殊分发: hls 致命错误不经过 video 元素 error 事件, 统一由此触发订阅者。
   *  1s 去抖: hls fatal destroy 后媒体层常再补一个 video:error, 双触发会把上层
   *  重试计数双扣、重复排重试任务。 */
  let lastErrorDispatchAt = 0
  function fireErrorListeners(): void {
    const now = Date.now()
    if (now - lastErrorDispatchAt < 1000) return
    lastErrorDispatchAt = now
    for (const { event, fn } of listenerRegistry) {
      if (event === 'error') fn()
    }
  }

  /** 单条注册 → ArtPlayer 事件挂载。error 不直挂(手动分发, 见 fireErrorListeners);
   *  useractive/userinactive 由 art 'control'(控制条显隐, state 参数)派生, 包装闭包
   *  存回 entry 供 off() 对称解绑。 */
  function attachEntryToArt(art: Artplayer, entry: PlayerListener): void {
    const { event, fn } = entry
    const artEvent = mapArtEvent(event)
    if (artEvent === null) return
    if (event === 'useractive') {
      entry.wrapped = (state: boolean) => {
        if (state) fn()
      }
    } else if (event === 'userinactive') {
      entry.wrapped = (state: boolean) => {
        if (!state) fn()
      }
    } else {
      entry.wrapped = fn
    }
    art.on(artEvent as Parameters<Artplayer['on']>[0], entry.wrapped as never)
  }

  /** 注册表 → ArtPlayer 事件挂载(构造后立即全量挂, 不等 ready —— 否则首个源的
   *  loadedmetadata 会在挂载前错过, 首播续播 seek 丢失)。 */
  function attachRegistryToArt(art: Artplayer): void {
    for (const entry of listenerRegistry) {
      attachEntryToArt(art, entry)
    }
  }

  /** hls 实例的 art 'destroy' 清理回调(换源时先摘旧的再挂新的, 防监听堆积)。 */
  let hlsDestroyHandler: (() => void) | null = null

  /** mpegts.js 实例的最小接口（不引入类型包：这依赖只在直播 FLV 路径用到）。 */
  interface FlvPlayerLike {
    attachMediaElement: (el: HTMLVideoElement) => void
    load: () => void
    play: () => Promise<void> | void
    pause: () => void
    destroy: () => void
    on: (event: string, cb: (...args: unknown[]) => void) => void
  }

  /** mpegts 模块形状（默认导出/命名导出两种打包形态都有，这里都兜住）。 */
  type MpegtsLike = {
    createPlayer: (
      mediaDataSource: Record<string, unknown>,
      config?: Record<string, unknown>,
    ) => FlvPlayerLike
    isSupported: () => boolean
    Events: Record<string, string>
  }

  let flvInstance: FlvPlayerLike | null = null
  /** FLV 实例的 art 'destroy' 清理回调（与 hls 同款：覆盖所有销毁路径）。 */
  let flvDestroyHandler: (() => void) | null = null
  /** 已经因「解析失败」降级过 FLV 的地址（一次性，防来回抖）。 */
  const flvDowngraded = new Set<string>()

  /** 销毁 FLV 实例（幂等）。 */
  function destroyFlv(art: Artplayer | null): void {
    if (flvDestroyHandler && art) {
      try {
        art.off('destroy', flvDestroyHandler)
      } catch {
        /* ignore */
      }
      flvDestroyHandler = null
    }
    const inst = flvInstance
    flvInstance = null
    if (!inst) return
    try {
      inst.pause()
    } catch {
      /* ignore */
    }
    try {
      inst.destroy()
    } catch {
      /* ignore */
    }
  }

  /**
   * mpegts.js 挂载（ArtPlayer customType 入口，直播 FLV）。
   *
   * 动态 import：FLV 是少数派路径，不该进首页包。参数按官方直播推荐：
   * 关 stash 缓冲、懒加载关、追直播边缘、自动清 sourcebuffer。
   */
  function attachFlv(this: Artplayer, video: HTMLVideoElement, url: string): void {
    const art = this
    destroyFlv(art)
    let cancelled = false

    import('mpegts.js')
      .then((mod) => {
        if (cancelled) return
        const m = (mod as unknown as { default?: MpegtsLike }).default
          ?? (mod as unknown as MpegtsLike)
        if (!m || typeof m.createPlayer !== 'function') {
          errorMessage.value = 'FLV 播放器加载失败'
          fireErrorListeners()
          return
        }
        if (typeof m.isSupported === 'function' && !m.isSupported()) {
          errorMessage.value = '当前浏览器不支持 FLV 播放'
          fireErrorListeners()
          return
        }
        const inst = m.createPlayer(
          { type: 'flv', isLive: true, url },
          {
            enableStashBuffer: false,
            lazyLoad: false,
            liveBufferLatencyChasing: true,
            autoCleanupSourceBuffer: true,
          },
        )
        inst.attachMediaElement(video)
        inst.on(m.Events?.ERROR ?? 'error', (...args: unknown[]) => {
          const detail = args.map((a) => String(a)).join(' ')
          errorMessage.value = detail || 'flv 播放错误'
          fireErrorListeners()
        })
        try {
          inst.load()
          void inst.play()
        } catch {
          /* play 失败交给 video 的 autoplay 策略，不算致命 */
        }
        if (cancelled) {
          try {
            inst.destroy()
          } catch {
            /* ignore */
          }
          return
        }
        flvInstance = inst
        flvDestroyHandler = () => {
          cancelled = true
          destroyFlv(art)
        }
        art.on('destroy', flvDestroyHandler)
      })
      .catch(() => {
        if (cancelled) return
        errorMessage.value = 'FLV 播放器加载失败'
        fireErrorListeners()
      })
  }

  /**
   * hls.js 挂载(ArtPlayer customType 入口)。
   * MSE 可用 → hls.js 接管(端侧 blob 清单唯一可播路径); 否则退化原生 HLS
   * (iPhone Safari, blob 清单播不了, 上层 PlayView 已按 isHlsSupported() 决定喂直链)。
   */
  function attachHls(this: Artplayer, video: HTMLVideoElement, url: string): void {
    const art = this
    // 换源前保存上一条 hls 会话的带宽估算, 供下次起播直接复用
    const prevHls = art.hls as Hls | undefined
    if (prevHls) {
      saveBandwidth(prevHls.bandwidthEstimate)
      try {
        prevHls.destroy()
      } catch {
        /* ignore */
      }
    }
    if (hlsDestroyHandler) {
      try {
        art.off('destroy', hlsDestroyHandler)
      } catch {
        /* ignore */
      }
      hlsDestroyHandler = null
    }

    if (Hls.isSupported()) {
      const lowBw = opts.lowBandwidth ?? false
      // 缓冲档位（用户 2026-11-25）：针对**当前播放**的 hls.js 分片缓冲，解决"一会停一下"。
      // 档位越高缓冲越深；默认档 1 = 40/80，与既有行为完全一致（usePlayer.spec 断言不变）。
      const hlsBufferParams = (low: boolean): { max: number; maxMax: number } => {
        const tier = bufferTier.value
        // 前方缓冲（秒）。2026-12-15 提高。
        //
        //  前提：线上多数源（如 lz）主清单**只有一个 STREAM-INF**（单码率），
        //  无法手动选清晰度、ABR 也无处可降。带宽不足时，「把缓冲存深」
        //  就成了唯一能改善体验的杆杆。
        //
        //  ⚠️ 实际生效值不是 maxMax，而是：
        //  hls.js `getMaxBufferLength` = min( **max**(8×maxBufferSize÷bitrate, maxBufferLength),
        //                                    maxMaxBufferLength )
        //  默认 maxBufferSize=60MB 且源声明码率 800k ⇒ 8×60MB/800k = 600 s；
        //  但若按**实测码率** 2 Mbps 算，字节容量只有 240 s ⇒ **maxMax 超过 240 也达不到**。
        //  所以档位表只给到 240（所有档都是真实可达值，不写空头支票）。
        //
        //  效果（带宽 94 kB/s、码率 250 kB/s）：满缓冲 B 秒能连续播 ≈1.6B 秒，
        //  150 s → 240 s、180 s → 288 s、240 s → 384 s。代价是单次等待也成比例变长。
        //
        //  内存（按 250 kB/s）：150 s ≈ 37 MB、180 s ≈ 45 MB、240 s ≈ 60 MB；
        //  加上回看 180 s（≈45 MB），总 ≈82/90/105 MB，均在 MSE 配额内留有余量。
        const table = [
          { max: 15, maxMax: 30 },
          { max: 40, maxMax: 150 },
          { max: 60, maxMax: 180 },
          { max: 120, maxMax: 240 }
        ]
        const pick = table[tier] ?? table[1]!
        // 弱网仍封顶，但不能再卡到 50 s：那恰好是「最需要存深」的用户被卡死。
        // 2026-12-15 由 50 放到 150。
        // 注：max 在 hls 的公式里是 max() 的一侧（相当于**下限**），不是上限；
        // 本表缩小 max 并不能“降低目标”，真正起作用的是 maxMax。保留它只为高码率场景兜底。
        return low ? { max: Math.min(pick.max, 25), maxMax: Math.min(pick.maxMax, 150) } : pick
      }
      const hls = new Hls({
        enableWorker: true,
        // 抗卡顿缓冲：实测源站 TTFB 0.4-0.9s/分片，更深缓冲显著减少 rebuffer。
        // 两个值的真实关系见 hlsBufferParams 的注释（max 是下限、maxMax 才是天花板）。
        maxBufferLength: hlsBufferParams(lowBw).max,
        maxMaxBufferLength: hlsBufferParams(lowBw).maxMax,
        // 回看缓冲：已播过的部分保留多久（2026-12-15 由 60s 提到 180s）。
        //
        // 为什么必须留着：hls.js 会按 `currentTime - backBufferLength` **把旧数据从
        // SourceBuffer 里剔掉**（dist 的 trimBuffers 以 media.currentTime 为基准）。
        // 剔掉后用户往回拖，哪怕本集已经看过，也得**重新下载** —— 而该源 CDN 的
        // `date` 写死导致缓存永久 stale，重下就是一次 304 往返（实测晚高峰 ~1.9s），
        // 体感就是「拉回去也在转圈」。60s 只能覆盖刚看过的一分钟，不够用。
        //
        // 为什么不能取 Infinity（hls.js 默认）：那等于把整集都留在内存里。
        // 2000k 码率下 45 分钟 ≈ 675 MB，远超 MSE 配额（Chrome 约 150MB/源），
        // 反而会 QuotaExceededError + 反复 evict。
        // 180s 在 2000k 下 ≈ 45 MB、在 4000k 下 ≈ 90 MB，都在安全区内。
        backBufferLength: 180,
        // 初始带宽估算: 弱网 800k 起播选低码率; 正常网 2M — 实测源站 1080p 变体约
        // 800k~2M, 估算偏高会"起播即选高码率→带宽不足→立刻降级", 起播反糊
        abrEwmaDefaultEstimate: readSavedBandwidth() ?? (lowBw ? 800_000 : 2_000_000),
        startLevel: -1
      })

      // ---- 并发分片预取（2026-11-25）----
      // 附加式：不改 hls.js 的加载链路，只并发预热"hls 正在加载的那个分片之后的 N 个"，
      // 让 hls.js 真去取时命中浏览器 HTTP 缓存（no-cache 源站最多多一次 304 校验）。
      // 只有 no-store 才自我禁用。锚点必须是 FRAG_LOADING（加载前线），不能用 FRAG_CHANGED
      //（播放位置永远在缓冲区后面，会白下已缓冲的分片 —— 2026-11-25 线上踩过）。
      // 档位 → 预取路数，见模块级 PREFETCH_LANES_BY_TIER；深度由「路数 × 60 s ÷ 分片时长」算。
      // 生效预取路数: 有 prefetchLanes 覆写（卡顿自动并行缓冲）用覆写值, 否则按档位表。
      const lanesNow = (): number => {
        if (opts.prefetchLanes !== undefined) {
          const v = unwrap(opts.prefetchLanes)
          if (typeof v === 'number') return Math.max(0, Math.trunc(v))
        }
        return prefetchLanesFor(bufferTier.value)
      }
      const prefetcher = createSegmentPrefetcher({
        ahead: 0, // 保底值：拿不到分片时长时才用，正常由 secondsPerLane 换算
        maxInflight: lanesNow(),
        secondsPerLane: SECONDS_PER_LANE
      })
      // 评审：hls 有多条销毁路径（本文件 hooks、loadInternal 的 staleHls、错误恢复等），
      // 逐条手挂必漏。挂到 hls 自身的 DESTROYING 事件上，一次覆盖所有路径
      //（dist 确认：Events.DESTROYING = "hlsDestroying"）。
      // 缓冲/卡顿时暂停预取（2026-12-11 用户反馈「加了并发预取反而更慢」）：
      // 预取是「为将来提速」，一旦当前分片正在等，它就是在抢用户当下的带宽 ——
      // 弱网下 3 路预取 + 1 路正载 = 4 路争抢，起播/续播都被拖慢。
      // 用 waiting/playing 切换暂停位，不销毁（恢复播放后自动接着预取）。
      // 单测里 video 是精简 mock（可能没有 addEventListener），生产环境必然有 —— 防御一下
      const canListen = typeof video.addEventListener === 'function'
      const pausePrefetch = (): void => prefetcher.setPaused(true)
      const resumePrefetch = (): void => prefetcher.setPaused(false)
      if (canListen) {
        video.addEventListener('waiting', pausePrefetch)
        video.addEventListener('playing', resumePrefetch)
        video.addEventListener('canplay', resumePrefetch)
      }
      const detachPrefetchPause = (): void => {
        if (!canListen) return
        video.removeEventListener('waiting', pausePrefetch)
        video.removeEventListener('playing', resumePrefetch)
        video.removeEventListener('canplay', resumePrefetch)
      }
      // 档位/路数覆写切换即时生效（下方 watch 创建）—— 销毁时一并解绑，避免旧会话 watch 泄漏
      let stopLanesWatch: (() => void) | undefined
      hls.on(Hls.Events.DESTROYING, () => {
        detachPrefetchPause()
        stopLanesWatch?.()
        stopLanesWatch = undefined
        prefetcher.destroy()
        // 销毁时撤掉指标出口，避免下次 init 前读到上一会话的陈旧数字
        try {
          delete (window as unknown as Record<string, unknown>).__jcPrefetchStats
        } catch {
          /* 静默：指标只是调试辅助 */
        }
      })

      // 指标出口（P6）：控制台跑 `__jcPrefetchStats()` 即可看到命中率/白跑率。
      // 为什么用 window 而不搞 UI：这是排障工具，不是用户功能；埋在控制台就行，
      // 但**必须存在** —— 否则「预取有没有用」永远只能靠 devtools 截图肉眼推。
      try {
        ;(window as unknown as Record<string, unknown>).__jcPrefetchStats = () =>
          prefetcher.getStats()
      } catch {
        /* 静默：极简环境（无 window）下不影响播放 */
      }

      // 档位（或 prefetchLanes 覆写）切换即时生效：hls.js 每个分片都会读最新 config，无需重建实例
      stopLanesWatch = watch(
        [bufferTier, () => (opts.prefetchLanes === undefined ? 0 : unwrap(opts.prefetchLanes))],
        () => {
          const bp = hlsBufferParams(lowBw)
          hls.config.maxBufferLength = bp.max
          hls.config.maxMaxBufferLength = bp.maxMax
          // 只调 setMaxInflight：深度由路数推导（内部会 computeAhead + pump）。
          // 不能调 setAhead(0)，那会把 ahead 直接置 0 ⇒ 预取被关掉。
          prefetcher.setMaxInflight(lanesNow())
        }
      )
      let prefetchFragments: { url: string; duration?: number }[] = []
      hls.on(Hls.Events.LEVEL_LOADED, (_e, data) => {
        try {
          // duration 必需：预取深度按「路数 × 60 s ÷ 平均分片时长」换算。
          prefetchFragments = (data?.details?.fragments ?? []).map((f) => ({
            url: f.url,
            duration: typeof f.duration === 'number' ? f.duration : undefined
          }))
          prefetcher.onLevel(prefetchFragments)
        } catch {
          /* 结构变动时静默：预取只是优化，绝不影响播放 */
        }
      })
      hls.on(Hls.Events.FRAG_LOADING, (_e, data) => {
        try {
          const url = data?.frag?.url
          if (!url) return
          // 只认主列表里的分片（音轨/字幕的 frag 不在 prefetchFragments 里，findIndex 返回 -1 自动跳过）
          const idx = prefetchFragments.findIndex((f) => f.url === url)
          if (idx >= 0) prefetcher.onLoading(idx)
        } catch {
          /* 同上 */
        }
      })

      // 致命错误自愈(先于 loadSource 注册): 网络错重试(上限 3 次, FRAG_BUFFERED 复位),
      // 媒体错 recoverMediaError(上限 2 次, 第二次轮换音频编解码), 超限销毁并冒泡
      // error 走上层重试/换源链路
      let netRetries = 0
      let mediaRetries = 0
      hls.on(Hls.Events.ERROR, (_evt, data) => {
        if (!data.fatal) return
        if (data.type === Hls.ErrorTypes.NETWORK_ERROR && netRetries < 3) {
          netRetries += 1
          hls.startLoad()
          return
        }
        if (data.type === Hls.ErrorTypes.MEDIA_ERROR && mediaRetries < 2) {
          mediaRetries += 1
          try {
            if (mediaRetries === 2) {
              hls.swapAudioCodec()
            }
            hls.recoverMediaError()
            return
          } catch {
            /* 落到销毁 */
          }
        }
        // 解析类致命错误 + 地址本来就不声明 m3u8 ⇒ 很可能「无后缀其实是 FLV」：
        // 一次性降级给 mpegts 再试；真·m3u8 的 404/坏清单不降级（避免掩盖真问题）。
        const looksLikeM3u8 = /\.m3u8(\?|#|$)/i.test(url)
        const parseFailed =
          data.type === Hls.ErrorTypes.NETWORK_ERROR || data.type === Hls.ErrorTypes.OTHER_ERROR
        const parseDetail = /manifestParsingError|manifestIncompatibleCodecs|manifestLoadError/i.test(
          data.details || '',
        )
        if (!looksLikeM3u8 && parseFailed && parseDetail && !flvDowngraded.has(url)) {
          flvDowngraded.add(url)
          try {
            hls.destroy()
          } catch {
            /* ignore */
          }
          art.hls = undefined
          art.type = 'flv'
          art.url = url
          return
        }
        errorMessage.value = data.details || 'hls fatal error'
        try {
          hls.destroy()
        } catch {
          /* ignore */
        }
        fireErrorListeners()
      })
      hls.on(Hls.Events.FRAG_BUFFERED, () => {
        netRetries = 0
      })
      // 码率切换后分辨率可能变化 → 重读宽高(等价旧 VHS 的 video resize 监听)
      hls.on(Hls.Events.LEVEL_SWITCHED, () => readVideoSize(art))

      hls.loadSource(url)
      hls.attachMedia(video)

      art.hls = hls
      hlsDestroyHandler = () => {
        saveBandwidth(hls.bandwidthEstimate)
        try {
          hls.destroy()
        } catch {
          /* ignore */
        }
      }
      art.on('destroy', hlsDestroyHandler)
    } else if (video.canPlayType('application/vnd.apple.mpegurl')) {
      // 原生 HLS(iOS Safari): blob 清单不可播, 喂进来的只会是直链(见 PlayView isHlsSupported 门)
      video.src = url
    } else {
      art.notice.show = '当前浏览器不支持 HLS 播放'
    }
  }

  function readVideoSize(art: Artplayer | null): void {
    const v = art?.video
    if (!v) return
    try {
      const w = v.videoWidth
      const h = v.videoHeight
      if (typeof w === 'number' && typeof h === 'number' && w > 0 && h > 0) {
        videoSize.value = { width: w, height: h }
      }
    } catch {
      // ignore
    }
  }

  /** url 是否按 HLS 装载(端侧 blob 清单无扩展名, 由调用方 mime 或扩展名共同判定)。 */
  function isHlsUrl(url: string, type?: string): boolean {
    if (type) return /mpegurl/i.test(type)
    return /\.m3u8(\?|#|$)/i.test(url)
  }

  /** 装载新源(不重建实例)。blob: 清单无扩展名, 必须显式 art.type 才能命中 customType。 */
  function loadInternal(art: Artplayer, url: string, type?: string): void {
    if (!url) return
    errorMessage.value = ''
    if (isHlsUrl(url, type)) {
      art.type = 'm3u8'
      destroyFlv(art)
    } else if (isFlvUrl(url, type)) {
      // FLV 直连：mpegts.js 接管；旧 hls 会话必须先销毁（否则带已关闭的 MediaSource 空转）
      art.type = 'flv'
      const staleHls = art.hls as Hls | undefined
      if (staleHls) {
        try {
          staleHls.destroy()
        } catch {
          /* ignore */
        }
        art.hls = undefined
      }
    } else {
      art.type = ''
      // 非 HLS/FLV 源: 两条自定义链都清掉
      const staleHls = art.hls as Hls | undefined
      if (staleHls) {
        try {
          staleHls.destroy()
        } catch {
          /* ignore */
        }
        art.hls = undefined
      }
      destroyFlv(art)
    }
    art.url = url
  }

  /**
   * 用户当前期望倍速（1 = 默认）。
   *
   * 为什么是可变状态而不是「init 时读一次的快照」（2026-12-11 缺陷修复）：
   * 旧实现把进页面时读到的缓存值存成 const，用户之后改倍速它不更新；
   * 而 loadedmetadata（切集/切源/seek）拿这个**旧快照**强制覆盖回去
   * ⇒ 表现是「改成 1.5 后一切集又变回上次那个值，怎么也改不回来」。
   * 现在它随 ratechange 更新，切集只负责恢复它。
   */
  let desiredRate = 1

  /** 把播放器倍速对齐到用户当前选择（ready / loadedmetadata 共用）。 */
  function applyDesiredRate(art: Artplayer): void {
    try {
      if (Math.abs(art.playbackRate - desiredRate) > 1e-6) {
        art.playbackRate = desiredRate
      }
    } catch {
      // ignore
    }
  }

  function init(el: HTMLElement): void {
    if (player.value) {
      return
    }
    const initialSrc = unwrap(opts.src)
    const initialType = unwrap(opts.type)
    const initialPoster = unwrap(opts.poster)

    // I-019: 倍速本地缓存 —— 记住用户选的倍速, 切源/切集/刷新后自动恢复
    // 档位用 1.3 而不是 1.25（2026-12-11 用户反馈「面板显示 1.3，实际却是 1.25」）：
    // ArtPlayer 渲染倍速标签用的是 `rate.toFixed(1)`（dist 内 `t === 1 ? '正常' : t.toFixed(1)`），
    // 1.25 会被**四舍五入显示成 "1.3"** —— 于是「看到的 1.3」与「实际的 1.25」对不上。
    // 改库不现实（`settings` 数组无渲染钩子，要改只能自建 setting 面板 = 接手选中态、
    // tooltip、ratechange 同步那一整套，且耦合其内部 API），故用真 1.3 让显示与实际一致。
    // 与安卓的差异：安卓 PlayerDialogHelper 硬编码 "1.25×" 且自己渲染标签，无四舍五入问题；
    // web 受 ArtPlayer 限制，选「显示准确」优先于「档位与安卓完全相同」（差 0.05，体感无差别）。
    const rateOptions = opts.playbackRates ?? [0.5, 1.0, 1.3, 1.5, 2.0]
    // 跟随用户最后一次选择（声明在组件作用域，见 applyDesiredRate 上方注释）
    desiredRate = readSavedPlaybackRate(rateOptions) ?? 1
    // 倍速面板档位交给调用方配置(不随 ArtPlayer 静态默认漂移), 保证与持久化校验一致
    Artplayer.PLAYBACK_RATE = rateOptions.slice()

    // 控制条自定义按钮(nextTV 范式): 「下一集」(播放按钮右侧)。
    // 弹幕开关/弹幕设置由 artplayer-plugin-danmuku 插件自带(控制条中部 apd-toggle/apd-config),
    // 过滤广告/自动连播收进 ArtPlayer 原生 settings 齿轮面板(opts.settings 透传)
    const customControls: Artplayer['option']['controls'] = []
    if (opts.nextEpisode) {
      nextEpisodeHandler = opts.nextEpisode.onClick
      customControls.push({
        name: 'next-episode',
        position: 'left',
        index: 15,
        tooltip: '下一集',
        html: buildNextEpisodeButton(),
        click: () => nextEpisodeHandler?.()
      })
    }
    // 控制条「选集」按钮(方案 §C7, next-episode 同范式): 右侧区列表图标, 点击交回调开 Teleport 面板。
    // 非全屏态的显隐由 PlayView 按 art 根类(art-fullscreen/art-fullscreen-web)CSS 控制。
    // `shouldMount()` 在建播放器时求值(此时 detail 已 load 完) —— 整片只有一集且单源时**不注册该按钮**
    // (2026-11-06 用户要求: 无可选内容就不显示)。
    if (opts.episodePicker && (opts.episodePicker.shouldMount?.() ?? true)) {
      episodePickerHandler = opts.episodePicker.open
      customControls.push({
        name: 'episode-picker',
        position: 'right',
        tooltip: '选集',
        html: buildEpisodePickerButton(),
        click: () => episodePickerHandler?.()
      })
    }
    // 弹幕插件(nextTV 同款): UI(开关/设置面板/发射器)与设置持久化由插件全托管
    const plugins: Artplayer['option']['plugins'] = []
    if (opts.danmuku) {
      plugins.push(artplayerPluginDanmuku(opts.danmuku))
    }

    // ArtPlayer option 校验对「显式存在但值为 undefined」的 key 会抛 Type Error
    // (poster: undefined 曾让 LiveView 构造直接失败 → 点击频道毫无反应),
    // 可选字段仅在确有值时传入。
    const artOptions: Artplayer['option'] = {
      container: el as HTMLDivElement,
      url: initialSrc,
      // 初始 mime 已知且为 HLS 时直接声明 type, 首个 blob 清单才能命中 customType
      type: !initialSrc
        ? ''
        : isHlsUrl(initialSrc, initialType)
          ? 'm3u8'
          : isFlvUrl(initialSrc, initialType)
            ? 'flv'
            : '',
      customType: {
        m3u8: attachHls,
        flv: attachFlv
      },
      autoplay: opts.autoplay ?? false,
      volume: typeof opts.volume === 'number' ? clamp01(opts.volume) : 0.6,
      muted: false,
      loop: opts.loop ?? false,
      // 直播模式: 隐藏进度/时长, hls.js 直播跟随
      isLive: opts.isLive ?? false,
      // 移动 Safari 默认全屏播放, playsinline 让它内嵌在页面里播
      playsInline: true,
      moreVideoAttr: {
        // 弱网友好: 仅拉时长 + 起播分片元数据, 不整段预载(hls.js 分片节奏由 maxBufferLength 管)
        preload: opts.preload ?? 'metadata'
      },
      // 键盘/移动端横滑手势全部关闭: 播放控制由自家 usePlayerGestures + handleKeydown
      // 统一约定(单击播停/双击全屏/长按 3x/渐进刮擦), 避免双重响应
      hotkey: false,
      gesture: false,
      fastForward: false,
      mutex: true,
      backdrop: true,
      // 直播模式不带倍速/画面比例（点播语义, 直播改倍速会造成缓冲漂移）
      setting: !(opts.isLive ?? false),
      playbackRate: !(opts.isLive ?? false),
      // 移除内置「画面比例」入口（用户 2026-11-25 要求）。该 option 是真/假开关
      // （artplayer dist:996 `if (option.aspectRatio) { this.add(aspectRatio$2(...)) }`），
      // 置 false 即不添加该项；运行时 setting.remove 会因面板装配时序而失效。
      aspectRatio: false,
      fullscreen: true,
      // 移动端不展示画中画和网页全屏(屏幕小、手势已覆盖等效操作, 节省控制条空间)
      fullscreenWeb: !(opts.isMobile ?? false),
      pip: !(opts.isMobile ?? false),
      miniProgressBar: true,
      controls: customControls
    }
    // 原生设置面板自定义项(弹幕开关/过滤广告/自动连播, nextTV 同款范式; 直播模式 setting=false 自动隐藏)
    if (opts.settings) {
      artOptions.settings = opts.settings
    }
    // 弹幕插件(nextTV 同款): 控制条中部开关 + 弹幕设置面板由插件托管
    if (plugins.length > 0) {
      artOptions.plugins = plugins
    }
    if (initialPoster) {
      artOptions.poster = initialPoster
    }

    const art = new Artplayer(artOptions)

    // 外部订阅构造后立即挂载(不等 ready —— art 的 ready 在首个源 canplay 才触发,
    // 首播的 loadedmetadata 若等 ready 再挂会错过, 首次进页续播 seek 会丢)
    attachRegistryToArt(art)
    suppressProgrammaticNotices(art)

    player.value = art

    art.on('ready', () => {
      ready.value = true
      // I-019: ready 时恢复上次倍速
      applyDesiredRate(art)
      // ready 时同步一次 paused，避免 autoplay 早于 'play' 事件挂载导致 UI 反向
      try {
        paused.value = art.video.paused
      } catch {
        // ignore
      }
    })

    art.on('video:play', () => {
      paused.value = false
    })
    art.on('video:pause', () => {
      paused.value = true
    })
    art.on('video:timeupdate', () => {
      currentTime.value = art.currentTime
    })
    art.on('video:loadedmetadata', () => {
      const d = art.duration
      if (Number.isFinite(d)) {
        duration.value = d
      }
      readVideoSize(art)
      // I-019: 切源/切集后新源可能重置倍速, 就绪时重新套用用户**当前**的选择
      applyDesiredRate(art)
    })
    art.on('video:durationchange', () => {
      const d = art.duration
      if (Number.isFinite(d) && d > 0) {
        duration.value = d
      }
    })
    art.on('video:error', () => {
      // video:error 收到的是 DOM Event(message 恒 undefined), 真实媒体错误读 video.error
      const mediaErr = art.video?.error
      errorMessage.value = mediaErr?.message || 'video error'
      fireErrorListeners()
    })
    art.on('video:canplay', () => {
      errorMessage.value = ''
      buffering.value = false
    })
    art.on('video:waiting', () => {
      // 缓冲中: 显示 loading, 让用户知道点击播放后有响应
      buffering.value = true
    })
    art.on('video:playing', () => {
      buffering.value = false
    })
    // 窗口/容器尺寸变化后重读分辨率
    art.on('resize', () => readVideoSize(art))
    // 倍速持久化: 用户主动选档位时更新「期望值 + 缓存」(手势临时倍速不落盘)
    art.on('video:ratechange', () => {
      if (tempRateActive) return
      try {
        const r = art.playbackRate
        // 只认面板提供的档位：第三方插件/系统级倍速设的非档位值（如 3x）不参与持久化，
        // 也不改期望值 —— 否则它会被当成「用户的选择」，每次切集都被强制套回去。
        // （注：1.3 现在的**是**档位值，勿据此判断非档位。）
        if (typeof r !== 'number' || !Number.isFinite(r) || !rateOptions.includes(r)) return
        desiredRate = r
        // 回到 1 倍速 = 恢复默认，必须**清除**缓存。
        // 旧实现 r === 1 时什么都不做 ⇒ localStorage 残留旧值 ⇒ 下次进页面又被恢复成旧倍速。
        if (r === 1) clearPlaybackRate()
        else savePlaybackRate(r)
      } catch {
        // ignore
      }
    })

    // 响应式 src / poster 切换
    if (typeof opts.src === 'object' && 'value' in (opts.src as object)) {
      watch(
        () => unwrap(opts.src),
        (next) => {
          if (!next || !player.value) {
            return
          }
          loadInternal(player.value, next, unwrap(opts.type))
          // 默认重新尝试播放
          if (opts.autoplay) {
            // 切源/切集时旧 play() promise 可能已被 pause() 打断 → reject(浏览器标准行为),
            // 不 catch 会产生 unhandledrejection 并被埋点当成 js-error 上报。静默吞掉。
            const ret = player.value.play() as Promise<void> | undefined
            void ret?.catch(() => undefined)
          }
        }
      )
    }
    if (opts.poster && typeof opts.poster === 'object' && 'value' in (opts.poster as object)) {
      watch(
        () => unwrap(opts.poster),
        (next) => {
          if (player.value && next) {
            player.value.poster = next
          }
        }
      )
    }
  }

  function dispose(): void {
    const p = player.value
    if (!p) {
      return
    }
    try {
      p.destroy(true)
    } catch {
      // ignore
    }
    player.value = null
    ready.value = false
    currentTime.value = 0
    duration.value = 0
    paused.value = true
    buffering.value = false
    videoSize.value = null
    errorMessage.value = ''
    nextEpisodeHandler = null
    episodePickerHandler = null
    // listenerRegistry 保留: 外部订阅随 composable 生命周期, 重建后由 init 全量重挂
  }

  function play(): Promise<void> | void {
    const p = player.value
    if (!p) {
      return
    }
    const ret = p.play()
    if (ret && typeof (ret as Promise<void>).then === 'function') {
      // 静默吞掉浏览器自动播放策略导致的 reject
      return (ret as Promise<void>).catch(() => undefined)
    }
  }

  function pause(): void {
    player.value?.pause()
  }

  function seek(seconds: number): void {
    const p = player.value
    if (!p) {
      return
    }
    const d = p.duration || 0
    // ArtPlayer 的 currentTime setter 会 clamp 到 [0, duration], duration 未就绪时
    // 任何 seek 都会被钳成 0(等于重置播放) —— 元数据到达前直接忽略
    if (d <= 0) {
      return
    }
    const target = Math.max(0, Math.min(seconds, d))
    p.currentTime = target
  }

  function seekBy(delta: number): void {
    const p = player.value
    if (!p) {
      return
    }
    const cur = p.currentTime || 0
    seek(cur + delta)
  }

  function setVolume(v: number): void {
    const p = player.value
    if (!p) {
      return
    }
    p.volume = clamp01(v)
    // ArtPlayer volume setter 自带 notice 提示; 程序化设置(键盘/手势)不打扰, 立即清掉
    try {
      p.notice.show = ''
    } catch {
      /* ignore */
    }
  }

  function load(url: string, type?: string): void {
    const p = player.value
    if (!p) {
      return
    }
    loadInternal(p, url, type)
  }

  function on(event: PlayerEventName, fn: (...args: unknown[]) => void): () => void {
    const entry: PlayerListener = { event, fn: fn as (...a: unknown[]) => void }
    listenerRegistry.push(entry)
    const p = player.value
    if (p) {
      attachEntryToArt(p, entry)
    }
    return () => off(event, fn)
  }

  function off(event: PlayerEventName, fn: (...args: unknown[]) => void): void {
    const idx = listenerRegistry.findIndex((x) => x.event === event && x.fn === fn)
    if (idx < 0) {
      return
    }
    const [entry] = listenerRegistry.splice(idx, 1)
    // 从实例对称解绑(否则一次性监听变永久监听: 重试/切过滤的 seek-back 会在
    // 后续每次 loadedmetadata 用过期位置重复 seek)
    const p = player.value
    if (p && entry && entry.wrapped) {
      const artEvent = mapArtEvent(event)
      if (artEvent) {
        try {
          p.off(artEvent as Parameters<Artplayer['off']>[0], entry.wrapped as never)
        } catch {
          /* ignore */
        }
      }
    }
  }

  onScopeDispose(() => {
    dispose()
  })

  /** ---- 触屏手势: 临时倍速(长按 3x)。倍速变化不写持久化缓存, 退出即恢复 ---- */
  let tempRateActive = false
  let tempRateBefore = 1
  function enterTempRate(rate: number): void {
    const p = player.value
    if (!p) return
    try {
      const cur = p.playbackRate
      tempRateBefore = typeof cur === 'number' ? cur : 1
      tempRateActive = true
      p.playbackRate = rate
    } catch {
      tempRateActive = false
    }
  }
  function exitTempRate(): void {
    const p = player.value
    if (!p || !tempRateActive) return
    tempRateActive = false
    try {
      p.playbackRate = tempRateBefore
      desiredRate = tempRateBefore
    } catch {
      // ignore
    }
  }

  /** 外部同步 ArtPlayer 原生 settings 面板开关项: 弹幕/过滤广告/自动连播等。
   * 通过 setting.update({name,switch,tooltip}) 刷新面板对应项 DOM 状态。 */
  function updateSettings(item: { name: string; switch?: boolean; tooltip?: string }): void {
    const p = player.value
    if (!p) return
    // setting.update 内部会 Object.assign(option, item) 并 re-render;
    // 若 item 无 switch/tooltip 则不触发重绘, 直接透传保持兼容
    try { p.setting.update(item as never) } catch { /* ignore */ }
  }

  return {
    player,
    ready,
    currentTime,
    duration,
    paused,
    buffering,
    videoSize,
    errored,
    init,
    dispose,
    play,
    pause,
    seek,
    seekBy,
    setVolume,
    load,
    enterTempRate,
    exitTempRate,
    on,
    off,
    updateSettings
  }
}

/** 程序化 play/pause/倍速的内置 notice(切集自动续播/键盘/手势高频触发)是视觉噪音:
 *  在实例上包装 notice.show setter 过滤这几类英文文案, 其余(音量等用户操作反馈)保留。 */
function suppressProgrammaticNotices(art: Artplayer): void {
  try {
    const notice = art.notice as unknown as { show: string }
    const desc = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(notice), 'show')
    if (!desc?.set || !desc.get) return
    Object.defineProperty(notice, 'show', {
      configurable: true,
      get: desc.get,
      set(this: unknown, value: string) {
        if (typeof value === 'string' && /^(Play|Pause|Rate:)/i.test(value.trim())) {
          return
        }
        desc.set!.call(this, value)
      }
    })
  } catch {
    /* 包装失败仅损失体验, 不影响功能 */
  }
}

/** 当前浏览器是否具备 MSE/HLS.js 播放条件(端侧 blob 清单可播的前提)。 */
export function isHlsSupported(): boolean {
  return Hls.isSupported()
}

function clamp01(n: number): number {
  if (Number.isNaN(n)) {
    return 0
  }
  return Math.max(0, Math.min(1, n))
}

/** 分辨率打标: 按视频实际宽高给出展示画质(行业通用阈值, 与源站标称无直接关系)。 */
export function resolutionLabel(width: number, height: number): string {
  if (width >= 3800 || height >= 2100) return '4K'
  if (width >= 2500 || height >= 1400) return '2K'
  if (width >= 1800 || height >= 950) return '1080P'
  if (width >= 1200 || height >= 680) return '720P'
  if (width >= 800 || height >= 460) return '480P'
  if (height > 0) return `${height}P`
  return '标清'
}
