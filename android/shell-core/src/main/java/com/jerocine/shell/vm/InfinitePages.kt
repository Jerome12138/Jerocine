package com.jerocine.shell.vm

import com.jerocine.shell.data.Card

/**
 * 下拉加载（无限滚动）的纯逻辑。**不含分页按钮**：列表滚到底部自动续页。
 *
 * 抽成纯函数的原因：三条列表页（分类库/演员/热榜）共用同一套「该不该加载下一页」
 * 与「追加去重」判据，写在 ViewModel / Fragment 里会各写一份、各漏一种边界。
 */
object InfinitePages {

    /** 距列表底部还剩几个 item 就提前触发加载（异步在途也不掉帧） */
    const val PREFETCH_DISTANCE = 6

    /**
     * 是否应该加载下一页。
     *
     * @param lastVisiblePosition 当前最后一个可见 item 的位置（含 footer 位时不传 footer）
     * @param itemCount 已展示的影片数（不含 footer）
     * @param hasNext 服务端/页模型判定还有下一页
     * @param loading 是否已有在途加载（避免重复请求）
     */
    fun shouldLoadMore(
        lastVisiblePosition: Int,
        itemCount: Int,
        hasNext: Boolean,
        loading: Boolean,
    ): Boolean {
        if (!hasNext || loading) return false
        if (itemCount <= 0) return false
        return lastVisiblePosition >= itemCount - PREFETCH_DISTANCE
    }

    /**
     * 追加下一页并按 mid 去重。
     *
     * 翻页边界可能重复返回同一条影片（服务端排序抖动 / 新片插入），
     * 直接 `existing + next` 会出现重复卡片，故按 mid 去重后再追加。
     */
    fun append(existing: List<Card>, next: List<Card>): List<Card> {
        if (next.isEmpty()) return existing
        if (existing.isEmpty()) return next
        val seen = existing.mapTo(HashSet()) { it.mid }
        val merged = ArrayList<Card>(existing.size + next.size)
        merged.addAll(existing)
        for (card in next) {
            if (seen.add(card.mid)) merged.add(card)
        }
        return merged
    }

    /** 列表底部状态文案：加载中 / 还有更多（空串，不占视觉）/ 到底了 */
    fun footerText(hasNext: Boolean, loading: Boolean): String = when {
        loading -> "加载中…"
        hasNext -> ""
        else -> "没有更多了"
    }
}