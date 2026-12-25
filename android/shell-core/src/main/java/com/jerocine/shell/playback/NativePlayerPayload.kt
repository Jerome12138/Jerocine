package com.jerocine.shell.playback

import com.jerocine.shell.data.PlayInfoResp
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class NativePlayerPayload(
    val sourcesJson: String,
    val currentSourceId: String,
    val startIndex: Int,
    val resumeMs: Long,
    val skipIntroMs: Long,
    val skipOutroMs: Long,
    val filmId: String,
    val filmName: String,
    /** 影片年份（弹幕聚合接口 title 匹配用, 2026-12-25 弹幕 M1）; 0 = 未知. */
    val year: Int = 0,
    /** 直播标志(Q③): 直播载荷必须 true → 播放器隐藏进度行/屏蔽 ±10s seek/短路预取; 影片缺省 false。 */
    val isLive: Boolean = false,
    /**
     * 接口根（到 /api/v1，无尾斜杠）。直播指南列按需拉 EPG 用；空则指南列不渲染
     * （player-core 无网络入口，不猜地址）。
     */
    val apiBase: String = "",
)

@Serializable
private data class NativeSource(
    val id: String,
    val name: String,
    /** 采集源质量档位（2026-12-25）：随 sources_json 透传给 player-core（未评=""）。 */
    val tier: String = "",
    /** 主分辨率（2026-12-25）：随 sources_json 透传（未知=""）。 */
    val resolution: String = "",
    val episodes: List<NativeEpisode>,
)

@Serializable
private data class NativeEpisode(
    val url: String,
    val title: String,
    /**
     * **裸集名**（F1, 2026-11-11 评审）：`title` 是「片名 · 集名」**展示用**拼接串，
     * 不能拿它当身份解析基准（片名会被当成栏目名 ⇒ epid 恒错且污染历史/缓存 ✗）。
     * 缺省空串。
     * <p>U6-c（2026-11-11 拍板）：端侧**已不再用它算 epid**（只读服务端下发的 `epid`）⇒
     * 本字段现仅作排查/测试用途。
     */
    val rawTitle: String = "",
    /**
     * 集身份（P1-1b / M2, 2026-11-11 评审）：由服务端派生表下发的 `epid`（随 sources_json 传到
     * player-core，与 urls/titles 一一对应）；缺省空串 ⇒ player-core 回退"本源现算"。
     */
    val epid: String = "",
)

fun buildNativePlayerPayload(
    info: PlayInfoResp,
    requestedSource: String,
    requestedEpisode: Int,
    skipIntroSec: Int,
    skipOutroSec: Int,
    resumeSec: Double = 0.0,
): NativePlayerPayload? {
    val sources = info.detail.sources
        .map { source ->
            NativeSource(
                id = source.id,
                name = source.name,
                tier = source.tier,
                resolution = source.resolution,
                episodes = source.episodes
                    .filter { it.link.isNotBlank() }
                    .map { episode ->
                        NativeEpisode(
                            url = episode.link,
                            title = "${info.detail.name} · ${episode.episode}".trim(),
                            // F1：显式带上**裸集名**供 epid 解析（与 web `nativePlay.ts` 同口径）
                            rawTitle = episode.episode,
                            // M2（2026-11-11 评审）：透传服务端 epid（缺省空串 ⇒ player-core 回退现算）
                            epid = episode.epid
                        )
                    }
            )
        }
        .filter { it.episodes.isNotEmpty() }

    if (sources.isEmpty()) return null

    val selected = sources.firstOrNull { it.id == requestedSource }
        ?: sources.firstOrNull { it.id == info.currentSource }
        ?: sources.first()
    val startIndex = requestedEpisode.coerceIn(0, selected.episodes.lastIndex)

    return NativePlayerPayload(
        // 只传「当前源」：全量源（24 源 × 2146 集 ≈ 627KB）直接塞 Intent extras 会撞 Binder
        // 事务上限 → TransactionTooLargeException → 每次播放闪退（2026-12-18 投影仪实测）。
        // 其余源由播放器自己向服务端拉 `/films/{mid}/play`（带 apiBase + filmId）；进程内存缓存，不落文件；
        // 打开切源弹窗时再自动刷新（见 PlayerActivity.maybeBootstrapSources / requestSourcesRefresh）。
        sourcesJson = Json.encodeToString(listOf(selected)),
        currentSourceId = selected.id,
        startIndex = startIndex,
        resumeMs = (resumeSec * 1000).toLong().coerceAtLeast(0L),
        skipIntroMs = skipIntroSec.coerceAtLeast(0) * 1000L,
        skipOutroMs = skipOutroSec.coerceAtLeast(0) * 1000L,
        filmId = info.detail.mid.toString(),
        filmName = info.detail.name,
        year = info.detail.year,
    )
}
