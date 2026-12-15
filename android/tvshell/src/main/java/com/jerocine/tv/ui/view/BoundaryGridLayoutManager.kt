package com.jerocine.tv.ui.view

import android.content.Context
import android.view.View
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 网格的焦点跨容器交接（2026-12-14 首版；2026-12-15 改为统一规则）。
 *
 * 现象（用户原话）：
 * 1. 「光标一直向右滑动，滑到没有元素的时候，会自动跳到更长的另外一行继续」；
 * 2. 「向下也是，会自动跳到下一列（左栏跳到右栏）」。
 *
 * 根因是 `FocusFinder` 做**几何最近**匹配：行末按 → 时同一行右侧没有元素，
 * 最近的可聚焦视图是**下一行**的卡片，于是焦点跑到下一行；列底按 ↓ 时同理。
 *
 * 修法见 [BoundaryFocus]：到头就不再让系统在本列表内找，而是**只在列表之外**找下一个。
 * 这里只负责回答"本列表在这个方向上是否还有同一行/下一行"。
 *
 * 这一版**不再有任何开关**：上一版给片库左栏的筛选小网格加了
 * `blockColumnEnd=false / blockRowEndDown=false`，结果"哪边该拦哪边该放"永远补不完 ——
 * 统一规则里"到头就换组、实在没有才停"对所有容器都成立，不需要逐处表态。
 */
class BoundaryGridLayoutManager(
    context: Context,
    spanCount: Int,
) : GridLayoutManager(context, spanCount) {

    override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
        val pos = positionOf(focused)
        if (pos == RecyclerView.NO_POSITION) return null

        // 整行宽的条目（标题/筛选行/footer）不参与列边界判定。
        // spanCount == 1 时"整行"就是"唯一那一列"，不能按整行豁免，否则单列网格永远不交接
        if (spanCount > 1 && spanSizeLookup.getSpanSize(pos) >= spanCount) return null

        return when (direction) {
            // 向右：只有「本行右侧确实还有格子」才交回框架。
            // 最后一行常常不满（6 列只排了 4 个），此时列号仍 < spanCount，
            // 但右侧已经没有格子 —— 那一步必须换成"跨容器"，不能跳到别的行。
            View.FOCUS_RIGHT ->
                if (hasRightNeighbor(pos)) null
                else BoundaryFocus.outside(focused, direction) ?: focused

            View.FOCUS_LEFT ->
                if (hasLeftNeighbor(pos)) null
                else BoundaryFocus.outside(focused, direction) ?: null

            View.FOCUS_DOWN ->
                if (hasDownNeighbor(pos)) null
                else BoundaryFocus.outside(focused, direction) ?: focused

            View.FOCUS_UP ->
                if (hasUpNeighbor(pos)) null
                else BoundaryFocus.outside(focused, direction) ?: null

            else -> null
        }
    }

    /**
     * focused 所在的 item 位置。
     *
     * focused 常是 item 内部的子 View（卡片里的 ImageView），而 `getPosition` 只认
     * **直接子级**（对非直接子会抛 ClassCastException —— 首页曾因此闪退过一次）。
     * 所以先找出「包含 focused 的那个直接子级」。
     */
    private fun positionOf(focused: View): Int {
        val child = childContaining(focused) ?: return RecyclerView.NO_POSITION
        return runCatching { getPosition(child) }.getOrDefault(RecyclerView.NO_POSITION)
    }

    private fun childContaining(focused: View): View? {
        for (i in 0 until childCount) {
            val c = getChildAt(i) ?: continue
            if (isDescendant(c, focused)) return c
        }
        return null
    }

    private fun isDescendant(ancestor: View, v: View): Boolean {
        var p: View? = v
        while (p != null) {
            if (p === ancestor) return true
            p = p.parent as? View
        }
        return false
    }

    /** 本行右侧是否还有格子（用行分组号判定，跨到下一行就不算） */
    private fun hasRightNeighbor(position: Int): Boolean {
        val next = position + 1
        if (next < 0 || next >= itemCount) return false
        return rowOf(next) == rowOf(position)
    }

    private fun hasLeftNeighbor(position: Int): Boolean {
        val prev = position - 1
        if (prev < 0) return false
        return rowOf(prev) == rowOf(position)
    }

    /** 上方是否还有可聚焦的格子行（跨整行标题不算） */
    private fun hasUpNeighbor(position: Int): Boolean {
        val currentRow = rowOf(position)
        var probe = position - 1
        while (probe >= 0) {
            val spanSize = spanSizeLookup.getSpanSize(probe)
            if (rowOf(probe) < currentRow && spanSize < spanCount) return true
            probe--
        }
        return false
    }

    /** 下一行是否还有格子（跨行才算真正能往下走） */
    private fun hasDownNeighbor(position: Int): Boolean {
        val last = itemCount - 1
        if (position >= last) return false
        val currentRow = rowOf(position)
        var probe = position + 1
        while (probe <= last && rowOf(probe) == currentRow) probe++
        return probe <= last
    }

    /** 行列分组号（同一行返回同值） */
    private fun rowOf(position: Int): Int =
        runCatching { spanSizeLookup.getSpanGroupIndex(position, spanCount) }.getOrDefault(position)

    /**
     * 供测试与调试：某位置在某方向上是否需要**跨容器交接**（本列表内已到头）。
     *
     * 必须复用上面那套邻居判定（2026-12-14 审查发现）：曾经这里按「列号」算，
     * 而拦截逻辑按「邻居存在性」算，两者结论会不一致（末行不满时列号说能走、实际没格子）。
     */
    fun handsOffAt(position: Int, direction: Int): Boolean {
        if (position < 0 || position >= itemCount) return false
        if (spanCount > 1 && spanSizeLookup.getSpanSize(position) >= spanCount) return false
        return when (direction) {
            View.FOCUS_RIGHT -> !hasRightNeighbor(position)
            View.FOCUS_LEFT -> !hasLeftNeighbor(position)
            View.FOCUS_DOWN -> !hasDownNeighbor(position)
            View.FOCUS_UP -> !hasUpNeighbor(position)
            else -> false
        }
    }
}