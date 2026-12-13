package com.jerocine.shell.vm

import com.jerocine.shell.data.Card

/**
 * 详情页「相关推荐」的条目选择（M6 Task 33）。纯逻辑，**不发任何网络请求**：
 * `related` 已经在 `GET /films/{mid}` 的详情响应里（服务端 `public.go:290` 已填 `Related`，
 * 客户端 `Models.kt:106` 已解析），这里只做筛选。
 *
 * 返回空列表 = 整行不出现（调用方据此隐藏整行，而不是显示一个空占位行）。
 */
object DetailRelatedPicker {

    /**
     * 上限 10 条。依据：横向行卡片 130dp + 间距 16dp ≈ 146dp/张，
     * 改 2 行网格后（6 列 × 2 行）取 **12**：正好铺满两行、不留半行。
     * 原值 10 是「横向滚动一行」时代的取值（一屏放得下 + 右侧留一点可翻），
     * 换成网格后 10 会让第二行只站 4 个、右边空两格（用户第 6 条反馈的「为什么只有 10 个」）。
     */
    const val MAX_ITEMS = 12

    /**
     * @param related 详情响应里的推荐列表（可为 null / 空）
     * @param currentMid 当前详情页自身的 mid；**按 mid 相等判定「自己」，不看标题**
     *   （同名不同片很常见，按标题会误杀真推荐）
     */
    fun pick(related: List<Card>?, currentMid: Long): List<Card> = related.orEmpty()
        .asSequence()
        .filter { it.mid > 0 && it.cover.isNotBlank() }
        .filter { it.mid != currentMid }
        .distinctBy { it.mid }
        .take(MAX_ITEMS)
        .toList()
}
