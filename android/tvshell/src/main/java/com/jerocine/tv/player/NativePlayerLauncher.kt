package com.jerocine.tv.player

import android.content.Context
import android.content.Intent
import com.jerocine.player.LivePlayerActivity
import com.jerocine.player.PlayerActivity
import com.jerocine.player.PlayerPayloadStore
import com.jerocine.shell.playback.NativePlayerPayload
import com.jerocine.shell.settings.SkipPolicy
import com.jerocine.shell.platform.SkipPrefs


fun launchNativePlayer(context: Context, payload: NativePlayerPayload) {
    // 目标 Activity 是公共播放模块 player-core 的实现(与 WebView 壳共用同一份播放器)
    // 按 payload.isLive 分流(2026-11-07 用户拍板): 直播 → LivePlayerActivity(专用直播壳),
    // 影片 → PlayerActivity(既有行为不动)。extras 两边照旧全传, 新 Activity 只读它需要的。
    // 直播：一律目录自取（2026-12-04 用户定稿「不兼容旧的了」）。壳层不再拼频道数据，
    // 分组/指南依赖的 group/tvgId 只有服务端有，播放器自己去要才不会有「分组没显示」。
    if (payload.isLive) {
        // 接口根以装配层为准：payload 里没带（老调用方）时不能让播放器停在「接口未配置」
        launchLiveCatalog(
            context,
            payload.apiBase.ifBlank { com.jerocine.shell.data.ServiceLocator.effectiveApiBase }
        )
        return
    }
    val intent = Intent(context, PlayerActivity::class.java).apply {
        // sources_json 不直接 putExtra：大载荷（如 2146 集 / 627KB）会撞 Binder 事务上限
        // （TransactionTooLargeException → 每次播放闪退）。下面统一走 PlayerPayloadStore：
        // 小载荷仍进 extras，大载荷写文件、Intent 只带路径。
        putExtra(PlayerActivity.EXTRA_CURRENT_SOURCE_ID, payload.currentSourceId)
        putExtra(PlayerActivity.EXTRA_START_INDEX, payload.startIndex)
        putExtra(PlayerActivity.EXTRA_RESUME_MS, payload.resumeMs)
        putExtra(PlayerActivity.EXTRA_SKIP_INTRO_MS, payload.skipIntroMs)
        putExtra(PlayerActivity.EXTRA_SKIP_OUTRO_MS, payload.skipOutroMs)
        // 自动连播：取值只经 SkipPolicy.autoNextExtraValue（唯一语义点，只认 "0" 为关）。
        // 注意 PlayerActivity 用的是 getBooleanExtra(EXTRA_AUTO_NEXT, true)，字符串 "0" 会被
        // Boolean.parseBoolean 判成 false —— 与 web「只有显式 "0" 才是关」同一结果，语义一致。
        putExtra(
            PlayerActivity.EXTRA_AUTO_NEXT,
            SkipPolicy.autoNextExtraValue(
                SkipPrefs.open(context).autoNextRaw(),
            ) == "1",
        )
        putExtra(PlayerActivity.EXTRA_FILM_ID, payload.filmId)
        putExtra(PlayerActivity.EXTRA_FILM_NAME, payload.filmName)
        // 弹幕聚合接口的 year 参数（2026-12-25 弹幕 M1）
        putExtra(PlayerActivity.EXTRA_FILM_YEAR, payload.year)
        putExtra(PlayerActivity.EXTRA_IS_LIVE, payload.isLive)
        // 接口根：影片也要传 —— 播放器自己拿它拉全量源（/films/{mid}/play）+ 咪咕签名配置。
        // payload.apiBase 缺省空（buildNativePlayerPayload 不填）→ 用壳层装配的 effectiveApiBase 兜底。
        putExtra(
            PlayerActivity.EXTRA_API_BASE,
            payload.apiBase.ifBlank { com.jerocine.shell.data.ServiceLocator.effectiveApiBase },
        )
    }
    PlayerPayloadStore.putInto(intent, context, payload.sourcesJson)
    context.startActivity(intent)
}

/**
 * 直播「自取目录」启动（2026-12-04 用户拍板）。
 *
 * 壳层不再预拉「全部源 × 全部频道」：直接起 LivePlayerActivity，由播放器自己
 * 先显示加载态、再拉上次看的那个源起播、其余源后台补 —— 点「直播」立刻有反应，
 * 各入口都走同一个 Activity + 同一个模式，行为一致。
 */
fun launchLiveCatalog(context: Context, apiBase: String) {
    val intent = Intent(context, LivePlayerActivity::class.java).apply {
        putExtra(PlayerActivity.EXTRA_CATALOG, true)
        putExtra(PlayerActivity.EXTRA_IS_LIVE, true)
        putExtra(PlayerActivity.EXTRA_FILM_NAME, "直播")
        putExtra(PlayerActivity.EXTRA_API_BASE, apiBase)
    }
    context.startActivity(intent)
}
