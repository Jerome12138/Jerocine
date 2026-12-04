/**
 * 直播 → 原生(APK)播放器派发（与影片 nativePlay.ts 同思路）。
 *
 * 映射：**直播源 = 播放器的「源」，频道 = 播放器的「集」** —— 于是 WebShell(TV 网页壳)
 * 内点频道即可拉起原生 ExoPlayer，播放器自带的「换源 / 选集」面板就是「换直播源 / 切频道」。
 *
 * 与影片派发的差异：直播**不建观看历史 record**、无续播、无跳片头片尾（符合直播语义）。
 */
import type { LiveChannel, LiveSource } from '@/types/live'
import { isNative, jerocine } from '@/utils/jerocineNative'

export interface LivePlaylistCfg {
  // 每个 episode 必须带 group：原生播放器的「频道分组」列就是按它归集的，
  // 丢了 group 会在浮层里退化成唯一一个「全部频道」（真机 2026-12-04 反馈）。
  sources: Array<{
    id: string
    name: string
    episodes: Array<{ url: string; title: string; group?: string; tvgId?: string; tvgName?: string }>
  }>
  currentSourceId: string
  startIndex: number
  filmId: string
  filmName: string
  /** Q③ 直播标志: JerocineBridge 读它写 EXTRA_IS_LIVE → PlayerSession.isLive
   *  （原生播放器据此隐藏进度行/屏蔽 ±10s seek/短路预取）。旧载荷无此键 = false 向后兼容。 */
  isLive: boolean
  /**
   * 目录自取（2026-12-04）：true 时 `sources` 可为空，播放器自己拉源/频道。
   * 与原生 `PlayerActivity.EXTRA_CATALOG` 一一对应。
   */
  catalog?: boolean
}

/**
 * 纯映射：源 + 各源频道 → playPlaylist 入参。
 * 无任何可播频道时返回 null（调用方据此回退网页内播放）。
 */
export function buildLivePlaylistCfg(
  sources: readonly LiveSource[],
  channelsBySource: ReadonlyMap<number, readonly LiveChannel[]>,
  currentSourceId: number,
  startChannelIndex: number,
  filmName = '直播'
): LivePlaylistCfg | null {
  const mapped = sources
    .map((s) => ({
      id: String(s.id),
      name: s.name,
      episodes: (channelsBySource.get(s.id) ?? [])
        .filter((c) => !!c.url)
        .map((c) => ({
          url: c.url,
          title: c.name || '频道',
          // 三件元数据必须一起带上：group 决定频道分组列，tvgId/tvgName 决定节目单匹配。
          // 只传 url/title 时原生侧 ts 契约里这几项是可选默认值（空串），
          // 于是分组列只剩「全部频道」、指南列永远「暂无该频道的节目单」。
          group: c.group || '',
          tvgId: c.tvgId || '',
          tvgName: c.tvgName || c.name || ''
        }))
    }))
    .filter((s) => s.episodes.length > 0)
  if (mapped.length === 0) return null

  const selected = mapped.find((s) => s.id === String(currentSourceId)) ?? mapped[0]!
  return {
    sources: mapped,
    currentSourceId: selected.id,
    startIndex: Math.min(Math.max(startChannelIndex, 0), selected.episodes.length - 1),
    // 非数字 filmId：避免原生回传 playerProgress 时被 web 当作影片进度处理
    filmId: '',
    filmName,
    // Q③: 直播载荷恒带 isLive=true（TV 壳 LivePlayer.buildLivePlayerPayload 同款标志）
    isLive: true
  }
}

/**
 * 有原生桥时派发原生播放。返回是否已派发（false → 调用方回退网页内播放）。
 */
export function dispatchNativeLive(
  sources: readonly LiveSource[],
  channelsBySource: ReadonlyMap<number, readonly LiveChannel[]>,
  currentSourceId: number,
  startChannelIndex: number,
  filmName = '直播'
): boolean {
  if (!isNative()) return false
  const cfg = buildLivePlaylistCfg(sources, channelsBySource, currentSourceId, startChannelIndex, filmName)
  if (!cfg) return false
  jerocine.playPlaylist(cfg)
  return true
}

/**
 * 「目录自取」派发（2026-12-04 用户拍板）。
 *
 * 认证：载荷只带标志，不带任何源/频道数据 —— 原生播放器一启动就显示加载态，
 * 自己拉上次看的那个源起播、其余源后台补。壳层因此**零等待**（此前要等
 * 「全部源 × 全部频道」拉齐，冷启动实测 3.5s 才拉起播放器，点卡片像没反应）。
 * 接口根由原生侧补齐（web 不需要知道 API 域）。
 */
export function dispatchLiveCatalog(filmName = '直播'): boolean {
  if (!isNative()) return false
  jerocine.playPlaylist({
    sources: [],
    currentSourceId: '',
    startIndex: 0,
    filmId: '',
    filmName,
    isLive: true,
    catalog: true
  })
  return true
}

/**
 * 原生壳 **路由守卫** 用：直接派发「目录自取」的原生直播播放器（跳过 web /live 列表页）。
 * 返回是否已派发（false → 调用方放行 web /live 兜底）。
 *
 * <p>起播定位（上次观看的源/频道）由播放器自己读记忆决定 —— 以前这里要先把全部
 * 源和频道拉完才能算出起点，是「点直播半天没反应」的主因。
 */
export async function dispatchNativeLiveForRoute(): Promise<boolean> {
  return dispatchLiveCatalog()
}
