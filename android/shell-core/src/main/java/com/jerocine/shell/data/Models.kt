package com.jerocine.shell.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 对齐生产 /api/v1 契约（server/internal/dto）。
 * 响应无 {code,data,msg} 信封，直接是数据本身。
 */

@Serializable
data class Card(
    val mid: Long = 0,
    val name: String = "",
    val cover: String = "",
    val cid: Long = 0,
    val pid: Long = 0,
    val cName: String = "",
    val subTitle: String = "",
    val area: String = "",
    val year: Int = 0,
    val state: String = "",
    val remarks: String = "",
    val dbScore: Double = 0.0,
    // 上映日期(ISO 前缀串: 2026-09-11 / 2026-07 / 2007), 源站未提供时缺省
    val pubDate: String = "",
    // 当前豆瓣榜位(1 起), 不在榜时缺省
    val hotRank: Int = 0,
    /**
     * 榜位来源榜单中文名(如「热门电影」) —— 2026-12-13 补。
     * 后端一直在返回，但模型没声明，被 ignoreUnknownKeys 静默丢掉，
     * 卡片角标只能写裸的 No.1，分不清是哪个榜(用户第 8 条反馈)。
     */
    val hotBoard: String = ""
)

@Serializable
data class NavCategory(
    val id: Long = 0,
    val pid: Long = 0,
    val name: String = "",
    // 000037 三开关拆分: show=顶栏导航显示(仅一级有意义; 旧 server 不返回时默认 true 兼容),
    // sidebarShow=侧边栏显示(一级+二级各自独立; tvshell 暂无侧边栏消费).
    val show: Boolean = true,
    val sidebarShow: Boolean = true,
    val children: List<NavCategory> = emptyList()
)

@Serializable
data class Episode(
    val episode: String = "",
    val link: String = "",
    /**
     * 集身份（P1-1b, 2026-11-10）：服务端派生表下发的 5 段串；空/缺省 = 未派生 ⇒ 原生侧回退实时解析。
     * M2（2026-11-11 评审）：本字段原**未透传** ⇒ player-core 的"优先读服务端 epid"在 TV 原生壳
     * **恒空转**（只能走本地现算）。补上后各入口口径一致。
     */
    val epid: String = ""
)

@Serializable
data class PlaySource(
    val id: String = "",
    val name: String = "",
    val episodes: List<Episode> = emptyList(),
    /** 采集源质量档位（2026-12-25, 服务端评定）：preferred 优选 / normal / poor / 空=未评。 */
    val tier: String = "",
    /** 主分辨率（2026-12-25, 服务端评定）：如 1920x1080; 空=无样本/未知。 */
    val resolution: String = ""
)

@Serializable
data class FilmDetail(
    val mid: Long = 0,
    val name: String = "",
    val cover: String = "",
    val cid: Long = 0,
    val pid: Long = 0,
    val cName: String = "",
    val subTitle: String = "",
    val actor: String = "",
    val director: String = "",
    val area: String = "",
    val language: String = "",
    val year: Int = 0,
    val classTag: String = "",
    val remarks: String = "",
    val state: String = "",
    val dbScore: Double = 0.0,
    val content: String = "",
    // —— 以下三项后端一直在返回，此前模型没声明 → 被静默丢弃 ——
    // 用户曾问「热度信息和上映信息为什么 web 端能展示」，根因就在这里：
    // API 有字段（server/internal/dto/film.go FilmDetail），安卓模型漏了。
    /** 上映日期(ISO 前缀串: 2026-09-11 / 2026-07 / 2007)，空 = 源站未提供 */
    val pubDate: String = "",
    /** 豆瓣榜位(1 起)，0 = 不在榜 */
    val hotRank: Int = 0,
    /** 榜位来源榜单中文名(如「热门综艺」)，空 = 不在榜 */
    val hotBoard: String = "",
    val playFrom: List<String> = emptyList(),
    val sources: List<PlaySource> = emptyList()
)

/** GET /home */
@Serializable
data class HomeRow(
    val nav: NavCategory = NavCategory(),
    val latest: List<Card> = emptyList(),
    val hot: List<Card> = emptyList()
)

@Serializable
data class HomeResp(
    val categories: List<NavCategory> = emptyList(),
    val rows: List<HomeRow> = emptyList()
)

/** GET /films/{mid} */
@Serializable
data class FilmDetailResp(
    val detail: FilmDetail = FilmDetail(),
    val related: List<Card> = emptyList()
)

/** GET /films/{mid}/play */
@Serializable
data class PlayInfoResp(
    val detail: FilmDetail = FilmDetail(),
    val current: Episode = Episode(),
    val currentSource: String = "",
    val currentEpisode: Int = 0,
    val related: List<Card> = emptyList()
)

/** GET /films/classify */
@Serializable
data class ClassifyResp(
    val title: NavCategory? = null,
    val news: List<Card> = emptyList(),
    val top: List<Card> = emptyList(),
    // recent(最近更新) 2026-11-07 随 web 分类页下线撤字段(update_stamp 是收录时间, 不具参考价值)
    // 高分榜(db_score 降序, 排除解说); scoredCount=0 时后端不返回该分区
    val score: List<Card> = emptyList(),
    val scoredCount: Long = 0
)

@Serializable
data class FilterTag(
    val name: String = "",
    val value: String = "",
)

@Serializable
data class FilmFilters(
    val titles: Map<String, String> = emptyMap(),
    val tags: Map<String, List<FilterTag>> = emptyMap(),
    val sortList: List<String> = emptyList(),
)

/** GET /auth/register-config → { mode: off|open|apply, smtpReady }（对齐 web `RegisterConfig`） */
@Serializable
data class RegisterConfigResp(
    val mode: String = "off",
    val smtpReady: Boolean = false,
)

/** 热榜筛选维度（GET /hotboard/filters → {boards, years, areas, languages}），对齐 web `HotBoardFilters` */
@Serializable
data class HotBoardFiltersResp(
    val boards: List<BoardOption> = emptyList(),
    val years: List<Int> = emptyList(),
    val areas: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
)

@Serializable
data class BoardOption(val value: String = "", val label: String = "")

/** 演员页筛选维度（GET /films/by-actor/facets → {years, categories}） */
@Serializable
data class ActorFacetsResp(
    val years: List<YearFacet> = emptyList(),
    val categories: List<CatFacet> = emptyList(),
)

@Serializable
data class YearFacet(val year: Int = 0, val count: Int = 0)

@Serializable
data class CatFacet(val pid: Long = 0, val count: Int = 0)

/** 分页 {list, page} */
@Serializable
data class PageMeta(
    val current: Int = 1,
    val size: Int = 0,
    val total: Long = 0,
    val pageCount: Long = 0
)

@Serializable
data class CardPage(
    val list: List<Card> = emptyList(),
    val page: PageMeta = PageMeta()
)

@Serializable
data class Paginated<T>(
    val list: List<T> = emptyList(),
    val page: PageMeta = PageMeta()
)

@Serializable
data class HistoryItem(
    val id: Long = 0,
    val userId: Long = 0,
    val mid: Long = 0,
    val playFrom: String = "",
    val sourceId: String = "",
    val episode: JsonElement? = null,
    val episodeIndex: Int = 0,
    val progress: Double = 0.0,
    val duration: Double = 0.0,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val name: String = "",
    val cover: String = "",
    val cName: String = "",
    val remarks: String = "",
    val card: Card? = null,
    /**
     * 集身份串（P0-3c, 2026-11-10）：`s=..|v=..|p=..|n=..|d=..`。
     * 续播时**优先按它定位集**（同源集序变化时 episodeIndex 会失效），未命中回退 episodeIndex。
     */
    val epid: String = ""
) {
    fun previewCard(): Card = card ?: Card(
        mid = mid,
        name = name,
        cover = cover,
        cName = cName,
        remarks = remarks
    )

    fun source(): String = sourceId.ifBlank { playFrom }

    fun episodeNumber(): Int {
        val numericEpisode = (episode as? JsonPrimitive)?.intOrNull
        return when {
            episodeIndex > 0 -> episodeIndex
            numericEpisode != null -> numericEpisode
            else -> 0
        }
    }

    /**
     * 历史卡的「看到第几集」文案。
     *
     * 服务端下发的 `episode` 有两种形态：**真实集名**（如「第 12 集」「EP12」「20260812期」）
     * 或者**裸序号**（如 `12`）。裸序号直接显示出来就是孤零零一个数字
     * （用户 2026-12-15 报「近期历史的影片图片底部的集名显示只有数字了」），所以这里补成「第 N 集」。
     *
     * 判定用"整串都是数字"，不做别的猜测：真集名原样显示，只有纯数字才包壳。
     */
    fun episodeLabel(): String {
        val label = (episode as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
        if (label.isEmpty()) return "第 ${episodeNumber() + 1} 集"
        val allDigits = label.all { it.isDigit() }
        // 服务端 user_history.episode 存的是 **0 基集下标**（POST 的 episodeIndex）:
        // 纯数字要 +1 才是显示集号（对齐 web episodeLabel 口径；2026-12-25 真机反馈:
        // 实际看到第 8 集，近期历史显示「第 7 集」）。「0」自然得「第 1 集」。
        if (allDigits) {
            val n = label.toIntOrNull() ?: 0
            // "0" 兼作「还未看到某集」占位: episodeIndex 有值时优先用它推算
            if (n == 0 && episodeIndex > 0) return "第 ${episodeIndex + 1} 集"
            return "第 ${n + 1} 集"
        }
        return label
    }

    fun progressFraction(): Float =
        if (duration > 0.0) (progress / duration).toFloat().coerceIn(0f, 1f) else 0f

    fun resumeSeconds(): Double = progress.toInt().coerceAtLeast(0).toDouble()
}

@Serializable
data class LocalHistoryRecord(
    val mid: Long = 0,
    val source: String = "",
    val episodeIndex: Int = 0,
    val progress: Double = 0.0,
    val duration: Double = 0.0,
    val name: String = "",
    val cover: String = "",
    val cName: String = "",
    val remarks: String = "",
    val updatedAt: Long = 0,
    /** 集身份串（P0-3c）：匿名态本地历史也存一份，登录合并后一并带上 */
    val epid: String = ""
) {
    fun toHistoryItem(): HistoryItem = HistoryItem(
        mid = mid,
        sourceId = source,
        episodeIndex = episodeIndex,
        progress = progress,
        duration = duration,
        updatedAt = updatedAt,
        name = name,
        cover = cover,
        cName = cName,
        remarks = remarks,
        epid = epid
    )
}

fun upsertLocalHistory(
    records: List<LocalHistoryRecord>,
    record: LocalHistoryRecord,
    limit: Int = 60,
): List<LocalHistoryRecord> =
    (listOf(record) + records.filterNot { it.mid == record.mid })
        .sortedByDescending { it.updatedAt }
        .take(limit.coerceAtLeast(0))

fun detailResumeHistory(
    mid: Long,
    isLoggedIn: Boolean,
    remoteHistories: List<HistoryItem>,
    localHistories: List<LocalHistoryRecord>,
): HistoryItem? =
    if (isLoggedIn) {
        remoteHistories.firstOrNull { it.mid == mid }
    } else {
        localHistories.firstOrNull { it.mid == mid }?.toHistoryItem()
    }

@Serializable
data class FavoriteItem(
    val id: Long = 0,
    val userId: Long = 0,
    val mid: Long = 0,
    val createdAt: Long = 0,
    val name: String = "",
    val cover: String = "",
    val cName: String = "",
    val remarks: String = "",
    val card: Card? = null
) {
    fun previewCard(): Card = card ?: Card(
        mid = mid,
        name = name,
        cover = cover,
        cName = cName,
        remarks = remarks
    )
}

@Serializable
data class LocalFavoriteRecord(
    val mid: Long = 0,
    val name: String = "",
    val cover: String = "",
    val cName: String = "",
    val remarks: String = "",
    val createdAt: Long = 0
) {
    fun toFavoriteItem(): FavoriteItem = FavoriteItem(
        mid = mid,
        createdAt = createdAt,
        name = name,
        cover = cover,
        cName = cName,
        remarks = remarks
    )
}

fun toggleLocalFavorite(
    records: List<LocalFavoriteRecord>,
    record: LocalFavoriteRecord,
    limit: Int = 60,
): Pair<List<LocalFavoriteRecord>, Boolean> {
    val exists = records.any { it.mid == record.mid }
    if (exists) return records.filterNot { it.mid == record.mid } to false

    val next = (listOf(record) + records)
        .sortedByDescending { it.createdAt }
        .take(limit.coerceAtLeast(0))
    return next to true
}

/** 设备码登录 */
@Serializable
data class DeviceCodeResp(
    val deviceCode: String = "",
    val userCode: String = "",
    val expiresIn: Int = 0,
    val interval: Int = 3
)

@Serializable
data class DevicePollResp(
    val status: String = "pending", // pending | ok
    val userName: String = "",
    val token: String = "",
    val expires: Long = 0,
    val role: Int = 0
)

@Serializable
data class LoginReq(
    val account: String,
    val password: String
)

@Serializable
data class LoginResp(
    val userName: String = "",
    val token: String = "",
    val expires: Long = 0,
    val role: Int = 0
)

/** GET /me */
@Serializable
data class MeResp(
    val id: Long = 0,
    val userName: String = "",
    val role: Int = 0
)

/**
 * GET /me/skip-settings 返回**每部片**的跳过配置数组（账号级，全量）。
 * intro=片头跳过秒数，outro=片尾提前进入下一集的秒数。0 表示不跳。
 */
@Serializable
data class SkipSetting(
    val mid: Long = 0,
    val intro: Int = 0,
    val outro: Int = 0
)

fun upsertLocalSkipSetting(
    settings: List<SkipSetting>,
    setting: SkipSetting,
): List<SkipSetting> =
    listOf(
        setting.copy(
            intro = setting.intro.coerceAtLeast(0),
            outro = setting.outro.coerceAtLeast(0),
        )
    ) + settings.filterNot { it.mid == setting.mid }

/** 未配置时的默认跳过（对齐 Web：片头 90s / 片尾 60s） */
object SkipDefaults {
    const val INTRO = 90
    const val OUTRO = 60
}

/** RFC7807 problem+json */
@Serializable
data class Problem(
    val code: Int = 0,
    val message: String = "",
    val traceId: String = ""
)
