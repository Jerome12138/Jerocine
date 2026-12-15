package com.jerocine.tv.ui.view

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 网格的焦点边界（2026-12-14 用户要求）。
 *
 * 现象（用户原话）：
 * 1. 「光标一直向右滑动，滑到没有元素的时候，会自动跳到更长的另外一行继续」；
 * 2. 「向下也是，会自动跳到下一列（左栏跳到右栏）」。
 *
 * 根因：`RecyclerView` 的焦点搜索交给系统的 `FocusFinder` 做**几何最近**匹配。
 * 行末按 → 时同一行右侧没有元素，几何上最近的可聚焦元素是**下一行**的卡片 ——
 * 于是焦点跑到下一行继续走；列底按 ↓ 时同理会被判到别的列/兄弟容器里。
 * 这在 TV 上很难受：用户想「到头就停」，结果光标自己乱窜。
 *
 * 这里在 `GridLayoutManager` 层拦掉这两种越界：
 * - 行末 RIGHT / 行首 LEFT → 原地不动
 * - **最后一行的 DOWN** → 原地不动
 *
 * 刻意**不拦**的方向（拦了会把用户困住）：
 * - 首行 UP：必须还能回到上方的标题/工具栏
 * - 单列列表的任何方向：左栏筛选这类单列列表要能整体离开去右侧网格，
 *   否则按 → 被拦、按 ↓ 也被拦，用户就出不去了
 *
 * 返回 `focused` 而不是 null：框架把「焦点还是自己」当作没有可移动目标，
 * 比返回 null 更稳定（null 在某些版本上会被父容器继续向上问，仍然跳走）。
 */
class BoundaryGridLayoutManager(
    context: Context,
    spanCount: Int,
    /**
     * 行末 → ／行首 ← 是否拦。
     *
     * **内容网格（影片/集格）用 true**：行末按 → 不该跳到下一行。
     * **嵌在别处的小网格用 false**：片库左栏的筛选 chip 网格属于这一类 ——
     * 它右侧就是结果网格，拦掉 → 用户永远出不去（2026-12-15 用户报
     * 「没法左右跳转到右栏」就是这个开关缺位造成的）。
     */
    private val blockColumnEnd: Boolean = true,
    /**
     * 最后一行 ↓ 是否拦。
     *
     * **内容网格用 true**（末行 ↓ 停住，别往 footer/别的容器窜）；
     * **竖向排列的小网格用 false**：片库左栏每个筛选组是一个网格，
     * 组末行 ↓ 必须能落到下一组（2026-12-15 用户报「各筛选区域间上下没法跳转」）。
     */
    private val blockRowEndDown: Boolean = true,
) : GridLayoutManager(context, spanCount) {

    /**
     * 列表**顶行按 ↑** 时要交给谁（通常是该页工具栏的返回按钮）。
     *
     * 为什么需要外部指定：历史页的第一行是跨整行的日期分组标题（不可聚焦），
     * 按 ↑ 时 RecyclerView 会先走 `onFocusSearchFailed` 想「向上滚并返回一个视图」，
     * 于是焦点停在列表里出不去（用户实测：回不到返回按钮；收藏页没有分组标题，正常）。
     * 这里在拦截层直接给出目标，绕开那条回退路径。
     */
    var boundaryUpTarget: (() -> View?)? = null

    override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
        if (spanCount <= 1) return super.onInterceptFocusSearch(focused, direction)
        val pos = positionOf(focused)
        if (pos == RecyclerView.NO_POSITION) return super.onInterceptFocusSearch(focused, direction)

        val span = spanIndexOf(pos)
        val spanSize = spanSizeLookup.getSpanSize(pos)
        // 整行宽的条目（标题/筛选行/footer）不参与列边界判定
        val fullSpan = spanSize >= spanCount
        val lastRow = isInLastRow(pos, focused)

        return when (direction) {
            // 向右：只有「本行右侧确实还有格子」才放行。
            // 不能只看列号：最后一行常常不满（6 列只排了 4 个），此时列号 3 仍 < 5，
            // 但右侧已经没有格子了 —— 系统会几何最近地跳到**别的行**（用户报的正是这个）。
            View.FOCUS_RIGHT ->
                if (blockColumnEnd && !fullSpan && !hasRightNeighbor(pos)) focused
                else super.onInterceptFocusSearch(focused, direction)

            View.FOCUS_LEFT ->
                if (blockColumnEnd && !fullSpan && !hasLeftNeighbor(pos, focused)) focused
                else super.onInterceptFocusSearch(focused, direction)

            View.FOCUS_UP ->
                // 顶行时优先交给页面指定目标（如工具栏返回按钮）；
                // **没有指定就交回框架**（保持各页原有行为，不要因为没配目标就把用户困住）
                if (!hasUpNeighbor(pos)) {
                    boundaryUpTarget?.invoke() ?: super.onInterceptFocusSearch(focused, direction)
                } else {
                    super.onInterceptFocusSearch(focused, direction)
                }

            View.FOCUS_DOWN ->
                if (blockRowEndDown && !hasDownNeighbor(pos)) focused
                else super.onInterceptFocusSearch(focused, direction)

            else -> super.onInterceptFocusSearch(focused, direction)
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

    /** item 的起始列 */
    private fun spanIndexOf(position: Int): Int =
        runCatching { spanSizeLookup.getSpanIndex(position, spanCount) }.getOrDefault(0)

    /**
     * 是否处于「最后一行」。
     *
     * 用几何判定而不是「位置 == itemCount-1」：网格最后一行可能不满，
     * 也可能有跨整行的 footer，按位置判会误判相邻行。
     */
    private fun isInLastRow(position: Int, focused: View): Boolean {
        val last = itemCount - 1
        if (last < 0) return true
        if (position >= last) return true
        val itemView = childContaining(focused) ?: return position == last
        val lastView = findViewByPosition(last) ?: return position == last
        if (itemView === lastView) return true
        val top = getDecoratedTop(itemView)
        val rowHeight = (getDecoratedBottom(itemView) - top).coerceAtLeast(1)
        return kotlin.math.abs(top - getDecoratedTop(lastView)) < rowHeight
    }

    /** 同一行内，右侧是否还有格子（用行分组号判定，跨到下一行就不算） */
    /**
     * 本行右侧是否还有格子。
     *
     * 只看 `position + 1` 是否同组：RecyclerView 的 item 顺序即阅读顺序，
     * 下一个位置若还落在同一行，就说明右边有东西。
     * （上一版这里写了个 `if (childContaining != null)` 的三元，两个分支完全相同 —— 纯残留，
     *   还白算一次 childContaining；审查时清掉。）
     */
    private fun hasRightNeighbor(position: Int, focused: View? = null): Boolean {
        val next = position + 1
        if (next < 0 || next >= itemCount) return false
        return rowOf(next) == rowOf(position)
    }

    private fun hasLeftNeighbor(position: Int, focused: View? = null): Boolean {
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
            val row = rowOf(probe)
            if (row < currentRow && spanSize < spanCount) return true
            if (spanSize >= spanCount) { probe--; continue }
            if (row < currentRow) return true
            probe--
        }
        return false
    }

    /** 下一行是否还有格子（跨行才算真正能往下走） */
    private fun hasDownNeighbor(position: Int, focused: View? = null): Boolean {
        val last = itemCount - 1
        if (position >= last) return false
        val currentRow = rowOf(position)
        // 从本行末尾往后找第一个格子，它是否落在下一行
        var probe = position + 1
        while (probe <= last && rowOf(probe) == currentRow) probe++
        return probe <= last && rowOf(probe) > currentRow
    }

    /** 行列分组号（同一行返回同值） */
    private fun rowOf(position: Int): Int =
        runCatching { spanSizeLookup.getSpanGroupIndex(position, spanCount) }.getOrDefault(position)

    /**
     * 供测试与调试：某位置在某个方向上是否会被拦下。
     *
     * **必须复用上面那套邻居判定**（2026-12-14 审查发现）：上一版这里仍按「列号」算，
     * 而拦截逻辑已改成「邻居存在性」，两者结论会不一致（末行不满时列号说能走、
     * 实际没有格子）。测试若只断言这里，等于在验证一份过期逻辑。
     */
    fun blocksAt(position: Int, direction: Int): Boolean {
        if (spanCount <= 1) return false
        val spanSize = spanSizeLookup.getSpanSize(position)
        if (spanSize >= spanCount) return false // 整行条目不受列边界约束
        return when (direction) {
            View.FOCUS_RIGHT -> blockColumnEnd && !hasRightNeighbor(position, null)
            View.FOCUS_LEFT -> blockColumnEnd && !hasLeftNeighbor(position)
            View.FOCUS_DOWN -> blockRowEndDown && !hasDownNeighbor(position, null)
            View.FOCUS_UP -> !hasUpNeighbor(position)
            else -> false
        }
    }

}