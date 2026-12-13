package com.jerocine.shell.vm

/**
 * 豆瓣榜位文案（2026-12-13）。
 *
 * 逐项对齐 web `src/utils/format.ts` 的 `formatHotBadge` / `hotBoardShort` / `hotBoardFull`
 * —— 三个函数各有用途，不能只抄一个：
 * - [full]：详情页「热度 豆瓣·热门综艺 No.2」（完整榜名）
 * - [short]：卡片角标「综艺 No.1」（榜单空间有限，用 2~3 字短名）
 * - [badge]：完整 badge 文案，含「豆瓣·」前缀
 *
 * 短名映射是**唯一来源**：未命中的榜单统一回落「热榜」，不裸露未裁剪的长榜名
 * （网页版就是这个口径，见 format.ts 的 HOT_BOARD_SHORT_MAP 注释）。
 */
object HotBoardLabels {

    /** 短名映射，逐项对齐 web 的 HOT_BOARD_SHORT_MAP */
    private val SHORT_MAP = mapOf(
        "热门电影" to "电影",
        "热门剧集" to "剧集",
        "热门综艺" to "综艺",
        "热门动漫" to "动漫",
        "正在上映" to "上映",
        "一周口碑榜" to "口碑",
    )

    /** 兜底名：榜单为空或未命中映射时用它（与 web 一致） */
    const val FALLBACK = "热榜"

    /** 短名：卡片角标用。未命中的榜单回落 [FALLBACK]，不显示原始长名。 */
    fun short(hotBoard: String?): String {
        val board = hotBoard?.trim().orEmpty()
        if (board.isEmpty()) return FALLBACK
        return SHORT_MAP[board] ?: FALLBACK
    }

    /** 全名：详情页用。缺失时回落 [FALLBACK]（此时仍有位次，需要给可显示的名字）。 */
    fun full(hotBoard: String?): String {
        val board = hotBoard?.trim().orEmpty()
        return board.ifEmpty { FALLBACK }
    }

    /**
     * 完整 badge：「豆瓣·热门电影 No.1」。
     * 位次或榜名任一缺失就返回空串 —— 位次离开榜名没有意义（web 同口径）。
     */
    fun badge(hotRank: Int, hotBoard: String?): String {
        val board = hotBoard?.trim().orEmpty()
        if (hotRank <= 0 || board.isEmpty()) return ""
        return "豆瓣·$board No.$hotRank"
    }

    /**
     * 卡片角标文案：「电影 No.1」。
     * 与 [badge] 的区别：这里用短名且不带「豆瓣·」前缀（角标只有一行空间）。
     * 位次缺失返回空串；榜名缺失回落「热榜」——此时位次仍要显示，否则角标只剩数字，
     * 用户看不懂（这正是第 8 条反馈的原始问题）。
     */
    fun cardText(hotRank: Int, hotBoard: String?): String {
        if (hotRank <= 0) return ""
        return "${short(hotBoard)} No.$hotRank"
    }
}