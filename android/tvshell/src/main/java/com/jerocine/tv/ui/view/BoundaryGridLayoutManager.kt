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
) : GridLayoutManager(context, spanCount) {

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
            View.FOCUS_RIGHT ->
                if (!fullSpan && span + spanSize >= spanCount) focused
                else super.onInterceptFocusSearch(focused, direction)

            View.FOCUS_LEFT ->
                if (!fullSpan && span == 0) focused
                else super.onInterceptFocusSearch(focused, direction)

            View.FOCUS_DOWN ->
                if (lastRow) focused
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

    /** 供测试与调试：查询某位置上是否会被边界拦下 */
    fun blocksAt(position: Int, direction: Int): Boolean {
        if (spanCount <= 1) return false
        val span = runCatching { spanSizeLookup.getSpanIndex(position, spanCount) }.getOrDefault(0)
        val spanSize = spanSizeLookup.getSpanSize(position)
        val fullSpan = spanSize >= spanCount
        return when (direction) {
            View.FOCUS_RIGHT -> !fullSpan && span + spanSize >= spanCount
            View.FOCUS_LEFT -> !fullSpan && span == 0
            else -> false
        }
    }
}