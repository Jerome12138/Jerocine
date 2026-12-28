import { ref } from 'vue'

/**
 * Web 端统一设置（2026-10-18）—— 本模块是这些开关的**单一数据源**：
 *
 *   - adFilter     广告过滤（jc-ad-filter, 默认开）—— 端侧本地过滤(唯一路径, 2026-10-28 起
 *                  服务端过滤已下线), 无 MSE 设备(iPhone 原生 HLS)自动走原始直链不过滤
 *   - autoPlayNext 自动连播（jerocine:autoPlayNext, 默认开）
 *
 * 数据存 web localStorage：
 *   - `/settings` 配置页与播放页「更多」菜单读写；
 *   - 播放页等消费方直接用本模块的响应式 ref —— 配置页改动即刻生效，无需刷新
 *     （PlayView 对 adFilter 的 watch 会自动重算播放源）。
 *   - 安卓原生端的设置抽屉是**独立一份**（Kotlin 侧持久化），与本模块无桥接。
 *   - 历史(2026-10-28 下线): filterMode(取源方式)/relayCache(全量中转) 随服务端过滤一并移除。
 */

/** 自动连播开关的本地持久化键 ('1'=开 '0'=关) —— 播放页开关与设置页共用 */
export const AUTO_PLAY_NEXT_KEY = 'jerocine:autoPlayNext'
export const AD_FILTER_KEY = 'jc-ad-filter'
export const DANMAKU_KEY = 'jc-danmaku'
/** 缓冲档位：0 省流 / 1 标准(默认) / 2 流畅 / 3 极致 —— 映射 preload 与预取提前量。 */
export const BUFFER_TIER_KEY = 'jc-buffer-tier'
/** 卡顿自动并行缓冲开关（'1'=开，默认开）：短时间多次卡顿时自动把预取路数抬到 2 路，
 *  观察期过后仍卡才交回换源逻辑；可在播放器设置面板里手动关闭（2026-12-28）。 */
export const AUTO_PARALLEL_BUFFER_KEY = 'jc-auto-parallel-buffer'

function readBool(key: string, def: boolean): boolean {
  try {
    const v = localStorage.getItem(key)
    if (v === null) return def
    return v === '1'
  } catch {
    return def
  }
}

function readInt(key: string, def: number, min: number, max: number): number {
  try {
    const v = Number(localStorage.getItem(key))
    if (!Number.isFinite(v)) return def
    return Math.min(max, Math.max(min, Math.trunc(v)))
  } catch {
    return def
  }
}

/* 模块级单例 ref：全站共享同一份状态 */
const adFilter = ref<boolean>(readBool(AD_FILTER_KEY, true))
const autoPlayNext = ref<boolean>(readBool(AUTO_PLAY_NEXT_KEY, true)) // 缺省视为开
/* 弹幕开关(P0): 与播放页/设置页共用; 不进 webSettingsSnapshot(快照契约对应原生抽屉, 弹幕不在抽屉范围)。
   ⚠️ 2026-10-26 改为默认关闭（用户级/本地级）: 关 = 不调弹幕获取接口; 需要时在设置页打开, 播放器弹幕设置里可对本集再开。 */
const danmaku = ref<boolean>(readBool(DANMAKU_KEY, false))
/* 缓冲档位（2026-11-25）：默认 1=标准，与调整前行为一致（preload=metadata / 预取提前 60s） */
const bufferTier = ref<number>(readInt(BUFFER_TIER_KEY, 1, 0, 3))
/* 卡顿自动并行缓冲（2026-12-28）：默认开 */
const autoParallelBuffer = ref<boolean>(readBool(AUTO_PARALLEL_BUFFER_KEY, true))

function persist(key: string, value: string): void {
  try {
    localStorage.setItem(key, value)
  } catch {
    /* 隐私模式忽略 */
    return
  }
  // 账号记忆: 设置持久化即通知云同步(useCloudSettings 防抖上报 /me/web-settings)
  try {
    window.dispatchEvent(new CustomEvent('jc-setting-changed', { detail: { key } }))
  } catch {
    /* ignore */
  }
}

export function setAdFilter(v: boolean): void {
  adFilter.value = v
  persist(AD_FILTER_KEY, v ? '1' : '0')
}

export function setAutoPlayNext(v: boolean): void {
  autoPlayNext.value = v
  persist(AUTO_PLAY_NEXT_KEY, v ? '1' : '0')
}

export function setDanmaku(v: boolean): void {
  danmaku.value = v
  persist(DANMAKU_KEY, v ? '1' : '0')
}

/** 设置「卡顿自动并行缓冲」开关（默认开）。 */
export function setAutoParallelBuffer(v: boolean): void {
  autoParallelBuffer.value = v
  persist(AUTO_PARALLEL_BUFFER_KEY, v ? '1' : '0')
}

/** 设置缓冲档位（0~3，越界自动夹取）。 */
export function setBufferTier(v: number): void {
  const n = Math.min(3, Math.max(0, Math.trunc(Number.isFinite(v) ? v : 1)))
  bufferTier.value = n
  persist(BUFFER_TIER_KEY, String(n))
}

export function useWebSettings() {
  return {
    adFilter,
    autoPlayNext,
    danmaku,
    bufferTier,
    autoParallelBuffer,
    setAdFilter,
    setAutoPlayNext,
    setDanmaku,
    setAutoParallelBuffer,
    setBufferTier
  }
}
