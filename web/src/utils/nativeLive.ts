/**
 * 直播 → 原生(APK)播放器派发。
 *
 * <p>**口径（2026-12-04 用户拍板）：频道数据只由播放器自己拉，Web 壳一律不传。**
 * 载荷只带「起播提示」（点的是哪个源、第几个频道）+ 目录自取标志；播放器启动即显示
 * 加载态，自己去 `/live/sources` 拉。好处是唯一数据源（服务端）—— 以前前端要先把
 * 「源 × 频道」全拉齐再塞给原生，不但冷启动要等 3.5s，还因为漏传 `group` 让分组列
 * 退化成唯一的「全部频道」（真机 2026-12-04 反馈）。
 */
import type { LiveChannel, LiveSource } from '@/types/live'
import { isNative, jerocine } from '@/utils/jerocineNative'

/**
 * 「目录自取」派发（2026-12-04 用户拍板）。
 *
 * 认证：载荷只带标志，不带任何源/频道数据 —— 原生播放器一启动就显示加载态，
 * 自己拉上次看的那个源起播、其余源后台补。壳层因此**零等待**（此前要等
 * 「全部源 × 全部频道」拉齐，冷启动实测 3.5s 才拉起播放器，点卡片像没反应）。
 * 接口根由原生侧补齐（web 不需要知道 API 域）。
 */
export function dispatchLiveCatalog(
  filmName = '直播',
  currentSourceId = 0,
  startIndex = 0
): boolean {
  if (!isNative()) return false
  jerocine.playPlaylist({
    sources: [],
    // 起播提示：用户点的是哪个源的第几个频道。播放器拉到目录后按它定位，
    // 查不到就回落到「上次观看」。数据本身仍由播放器自己拉。
    currentSourceId: currentSourceId > 0 ? String(currentSourceId) : '',
    startIndex: Math.max(0, startIndex),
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
