package com.jerocine.shell.data

import kotlinx.serialization.Serializable

/**
 * 后台轮播位（`GET /api/v1/banners`）。
 *
 * 2026-12-13 补：用户反馈「hero 里的影片跟 web 轮播图不一样」——
 * 查下来安卓端 `HeroItems.derive(banners = null, rows = rows)` 把 banners **写死为 null**，
 * 从来没调过这个接口，于是永远走「影片派生」分支；而 web 端是
 * **后台轮播位优先、空了才回退影片派生**（HomeView.vue 的 `heroSlides`）。
 * 两边数据源不同，内容自然对不上。
 *
 * 字段与线上返回逐项对齐：
 * - `source`：`banner` = 后台手工配置位；`fallback` = 后端自动补位（同一接口混排）
 * - `image`：主视觉**横图**，可能是相对路径（如 `/filestore/backdrop/167280.webp`）
 * - `poster`：竖版海报（完整 URL）
 * - `subtitle`：副标题，直接当 hero 的备注行用（如「已完结」「更新至第13集」）
 * - `dbScore` / `classTag` / `hotRank` / `hotBoard`：由后端按 mid 补齐，
 *   纯自定义位（无 mid）时缺省 —— 这就是 web 注释里说的「描述行自动少这几项」
 */
@Serializable
data class BannerItem(
    val source: String = "",
    val bannerId: Long = 0,
    val mid: Long = 0,
    val name: String = "",
    val subtitle: String = "",
    /** 主视觉横图；相对路径时要拼站点根 */
    val image: String = "",
    /** 竖版海报（完整 URL） */
    val poster: String = "",
    val link: String = "",
    val dbScore: Double = 0.0,
    val classTag: String = "",
    val hotRank: Int = 0,
    val hotBoard: String = "",
) {
    /**
     * 转成首页 hero 用的 [Card]。
     *
     * 图片取 `image`（主视觉横图）优先、退回 `poster`：
     * hero 是横向大图位，用竖版海报拉伸会糊。
     */
    fun toCard(baseUrl: String): Card = Card(
        mid = mid,
        name = name,
        cover = pickImage(baseUrl),
        remarks = subtitle,
        dbScore = dbScore,
        hotRank = hotRank,
    )

    /** 相对路径（以 / 开头且无 scheme）要拼站点根，否则直接返回 */
    fun pickImage(baseUrl: String): String {
        val raw = image.ifBlank { poster }
        if (raw.isBlank()) return ""
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        if (!raw.startsWith("/")) return raw
        return baseUrl.trimEnd('/') + raw
    }
}