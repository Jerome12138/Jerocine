package com.jerocine.shell.vm

import com.jerocine.shell.data.Card
import com.jerocine.shell.data.HomeRow

/**
 * hero 的内容与跳转判定（M6 Task 31 第二轮）。纯逻辑。
 */

/** hero 一项：图片 + 点击目标。 */
data class HeroItem(
    val title: String,
    val imageUrl: String,
    val target: HeroTarget,
)

sealed interface HeroTarget {
    /** 站内影片详情 */
    data class Film(val mid: Long) : HeroTarget

    /** 站外链接（http/https） */
    data class External(val url: String) : HeroTarget

    /** 无可用目标：不跳，点击只落在当前焦点上 */
    data object None : HeroTarget
}

object HeroItems {

    /** hero 上限（规格 §5.10：最多 5 张）。 */
    const val MAX_ITEMS = 5

    /** 站内影片地址里能认出的 mid 形态：/movie/123、/detail/123、?mid=123 */
    private val IN_SITE_MID_PATTERNS = listOf(
        Regex("""/movie/(\d+)"""),
        Regex("""/detail/(\d+)"""),
        Regex("""[?&]mid=(\d+)"""),
    )

    /**
     * link 判定。三类之外的模糊地带：**本站域名但解析不出 mid** 一律按站外处理
     * （理由见 [classifyLink]）。
     */
    fun classifyLink(link: String?, ourHost: String? = null): HeroTarget {
        val trimmed = link?.trim().orEmpty()
        if (trimmed.isEmpty()) return HeroTarget.None

        val midFromQuery = Regex("""[?&]mid=(\d+)""").find(trimmed)?.groupValues?.get(1)?.toLongOrNull()
        if (midFromQuery != null && midFromQuery > 0) return HeroTarget.Film(midFromQuery)

        // 只有 /movie/ /detail/ 这种形态才当「本站影片地址」
        for (pattern in IN_SITE_MID_PATTERNS) {
            val mid = pattern.find(trimmed)?.groupValues?.get(1)?.toLongOrNull()
            if (mid != null && mid > 0) return HeroTarget.Film(mid)
        }

        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            // 模糊地带取舍：本站域名但解析不出 mid → **当站外**（见下）
            return HeroTarget.External(trimmed)
        }
        // 既不是 http(s) 也解析不出 mid：无法安全跳转，按「无目标」处理而不是猜
        return HeroTarget.None
    }

    /**
     * 派生 hero 列表：**banners 非空就用 banners，绝不与首页派生混排**。
     *
     * 混排的问题不是「哪张图好看」，而是排序不可解释：用户看不出第 3 张为什么是它。
     * 所以 banners 一旦有内容，首页派生整条路径都不参与。
     *
     * @param banners 运营 banners（可空/可空列表，请求失败按空处理）
     * @param rows 首页各行，hot 优先、latest 兜底
     */
    fun derive(
        banners: List<Card>?,
        rows: List<HomeRow>,
        ourHost: String? = null,
    ): List<HeroItem> {
        val fromBanners = banners.orEmpty()
        if (fromBanners.isNotEmpty()) {
            return dedupe(fromBanners).take(MAX_ITEMS).map { it.toHero(ourHost) }
        }
        val ordered = rows.mapNotNull { row -> row.hot.firstOrNull() ?: row.latest.firstOrNull() }
            .ifEmpty { rows.flatMap { it.hot.ifEmpty { it.latest } } }
        return dedupe(ordered).take(MAX_ITEMS).map { it.toHero(ourHost) }
    }

    private fun dedupe(cards: List<Card>): List<Card> =
        cards.filter { it.mid > 0 || it.cover.isNotBlank() }.distinctBy { it.mid }

    private fun Card.toHero(ourHost: String?): HeroItem {
        // Card 侧只带 mid / cover / name，没有 link 字段；link 判定单独由 classifyLink 承担
        val target = if (mid > 0) HeroTarget.Film(mid) else HeroTarget.None
        return HeroItem(title = name, imageUrl = cover, target = target)
    }
}
