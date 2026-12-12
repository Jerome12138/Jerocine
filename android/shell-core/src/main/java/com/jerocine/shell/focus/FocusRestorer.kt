package com.jerocine.shell.focus

/**
 * 焦点恢复的执行层（M6 Task 30 第二轮）。纯逻辑 + 回调，不碰 Android 类型，因此可单测。
 *
 * 只做三件事：
 * 1. 离开时记锚点（[record]）：位置 + 稳定标识；
 * 2. 列表提交后按 [FocusTarget] 决策滚动并请求焦点（[restore]）；
 * 3. **恢复失败绝不抛出**——列表还没提交完、ViewHolder 还没绑定就请求焦点，
 *    在真机上会拿到 null 或直接抛，界面不能因为「想恢复焦点」而崩。
 *
 * 调用约定（重要，代码保证）：[restore] 必须在 `submitList(items) { ... }` 的
 * commit 回调里调用。RecyclerView 的 item 数量与 ViewHolder 在那之后才一致；
 * 提前调用会滚到不存在的行。这条属于生命周期时序，单测覆盖不到（见用例说明）。
 */
data class RestoreOutcome(
    val position: Int,
    val reason: FocusReason,
    /** 焦点是否真的请求成功；false 时调用方应退回到「首页默认焦点」之类的兜底 */
    val focusGranted: Boolean,
)

class FocusRestorer {

    var anchor: FocusAnchor? = null
        private set

    fun record(position: Int?, stableId: Long?, offset: Int = 0) {
        anchor = FocusAnchor(position = position, stableId = stableId, offset = offset)
    }

    fun clear() {
        anchor = null
    }

    /**
     * @return 决策结果；**列表为空时返回 null**（没有任何可聚焦的条目）
     */
    fun restore(
        stableIds: List<Long>,
        scroll: (Int, Int) -> Unit,
        focus: (Int) -> Boolean,
    ): RestoreOutcome? {
        val resolution = FocusTarget.resolve(anchor, stableIds) ?: return null
        // 滚动与请求焦点都吞掉异常：这是「恢复体验」而不是「业务必须成功」
        // 带 offset：`scroll(position, offset)` 才能回到离开时的同一视觉位置；
        // 只给 position 的实现（scrollToPosition）会把该项对齐到视口顶部，位置就变了。
        //
        // 但偏移只在「确实回到了同一个条目」时才有意义：
        // - SAME_POSITION：就是它，偏移照用；
        // - BY_STABLE_ID：同一部影片换了位置，偏移是「该项相对视口」的量，仍然适用；
        // - FIRST_ITEM：锚点已经不在列表里（比如被删了），套用旧偏移会把它顶到半屏外，
        //   这里必须归零 —— 否则「恢复失败」会表现成「列表被莫名滚走一段」。
        val offset = if (resolution.reason == FocusReason.FIRST_ITEM) 0 else (anchor?.offset ?: 0)
        runCatching { scroll(resolution.position, offset) }
        val granted = runCatching { focus(resolution.position) }.getOrDefault(false)
        return RestoreOutcome(resolution.position, resolution.reason, granted)
    }
}
