package com.jerocine.shell.vm

import com.jerocine.shell.data.FilmDetail

data class DetailTvMeta(val label: String, val value: String)

data class DetailTvModel(
    val chips: List<String>,
    val meta: List<DetailTvMeta>,
    val summary: String,
    /**
     * 豆瓣热度文案（如「豆瓣·热门综艺 No.2」）—— 2026-12-13 新增。
     * 用户问「热度信息和上映信息为什么 web 端能展示」，根因是后端 FilmDetail 一直返回
     * pubDate / hotRank / hotBoard，而安卓模型类没声明，被 ignoreUnknownKeys 静默丢掉。
     * 模型补齐后这里才有值可给；一行「热度 …」单独放，因为它的文案形式与其他 meta 不同。
     */
    val hotBadge: String = "",
)

fun deriveDetailTvModel(detail: FilmDetail): DetailTvModel {
    val chips = buildList {
        if (detail.year > 0) add(detail.year.toString())
        if (detail.cName.isNotBlank()) add(detail.cName)
        if (detail.area.isNotBlank()) add(detail.area)
        splitDetailNames(detail.classTag, max = 6).forEach { add(it) }
    }.distinct().take(6)

    val meta = buildList {
        // 上映日期放第一项（web 顺序：上映 → 状态 → 语言）
        detail.pubDate.takeIf { it.isNotBlank() }?.let { add(DetailTvMeta("上映", it)) }
        detail.remarks.takeIf { it.isNotBlank() }?.let { add(DetailTvMeta("状态", it)) }
        detail.language.takeIf { it.isNotBlank() }?.let { add(DetailTvMeta("语言", it)) }
        splitDetailNames(detail.director, max = 6).takeIf { it.isNotEmpty() }?.let {
            add(DetailTvMeta("导演", it.joinToString(" / ")))
        }
    }

    return DetailTvModel(
        chips = chips,
        meta = meta,
        summary = detail.content.cleanDetailSummary(),
        hotBadge = HotBoardLabels.badge(detail.hotRank, detail.hotBoard),
    )
}

private fun splitDetailNames(raw: String, max: Int): List<String> =
    raw.split(Regex("[,，、/\\s]+"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .take(max)

private fun String.cleanDetailSummary(): String =
    replace(Regex("<[^>]*>"), " ")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace(Regex("\\s+"), " ")
        .trim()
