package com.jerocine.tv.ui.view

import android.content.Context
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 单列列表的焦点边界（2026-12-14）。
 *
 * 与 [BoundaryGridLayoutManager] 同一诉求，但只针对**单列**列表：
 * 用户原话「向下也是，会自动跳到下一列（左栏跳到右栏）」—— 片库左栏的筛选列
 * 是单列竖向列表，在最后一项按 ↓ 时系统会去几何最近的可聚焦元素，
 * 结果落到了右栏网格的第一行（看着像「跳到另一列去了」）。
 *
 * 只拦 DOWN、且只在最后一项拦：
 * - → 仍然放行 —— 用户需要靠它从筛选列进入右侧海报网格；
 * - ↑ 仍然放行 —— 回到返回按钮/标题；
 * 拦太多会把用户困在筛选列里出不来。
 */
class BoundaryLinearLayoutManager(
    context: Context,
) : LinearLayoutManager(context, VERTICAL, false) {

    override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
        if (direction == View.FOCUS_DOWN && isLastItem(focused)) return focused
        return super.onInterceptFocusSearch(focused, direction)
    }

    /** focused 是否落在最后一个 item 上（focused 可能是 item 内部子 View） */
    private fun isLastItem(focused: View): Boolean {
        val last = itemCount - 1
        if (last < 0) return true
        var p: View? = focused
        while (p != null) {
            if (p.parent is RecyclerView) {
                return runCatching { getPosition(p!!) }.getOrDefault(-1) >= last
            }
            p = p.parent as? View
        }
        return false
    }
}