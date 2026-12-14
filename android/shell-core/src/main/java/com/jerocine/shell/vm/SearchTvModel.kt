package com.jerocine.shell.vm

import com.jerocine.shell.data.Card

data class SearchTvModel(
    val query: String,
    val hotKeywords: List<String>,
    val histories: List<String>,
    val results: List<Card>,
    val emptyTitle: String,
    val emptyDesc: String,
)

/**
 * 搜索键盘键位（2026-12-14 改动）：**去掉「搜索」键**。
 *
 * 用户口径：每点一个字母就立即触发搜索，不需要单独的提交键 ——
 * 输入即搜的体验比「打完整串再按搜索」快一步，也省掉键盘最后一行。
 * 退格/空格/清空 仍是功能键（它们不构成搜索词，但同样触发一次刷新）。
 */
fun searchKeyboardKeys(): List<String> =
    "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".map(Char::toString) +
        listOf("退格", "空格", "清空")

fun deriveSearchTvModel(
    keyword: String,
    hotKeywords: List<String>,
    histories: List<String>,
    results: List<Card>,
): SearchTvModel {
    val query = keyword.trim()
    return SearchTvModel(
        query = query,
        hotKeywords = hotKeywords.take(8),
        histories = histories.take(6),
        results = results.take(12),
        emptyTitle = if (query.isBlank()) "开始你的搜索" else "未查询到对应影片",
        emptyDesc = if (query.isBlank()) {
            "输入片名或拼音首字母"
        } else {
            "换一个关键词试试，或从首页分类发现内容"
        },
    )
}
