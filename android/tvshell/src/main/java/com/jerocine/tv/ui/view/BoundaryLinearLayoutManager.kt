package com.jerocine.tv.ui.view

import android.content.Context
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 单行/单列列表的焦点边界（2026-12-14）。
 *
 * 覆盖两种场景：
 *
 * **1. 竖向单列**（片库左栏筛选列，[BoundaryLinearLayoutManager]）：
 *    末项按 ↓ 不该跳到右栏网格。用户原话「向下也是，会自动跳到下一列（左栏跳到右栏）」。
 *
 * **2. 横向单行**（首页「近期历史」3 张卡、「热门榜单 / 最新上架」影片行，
 *    [BoundaryHorizontalLayoutManager]）：行末按 → 不该跳到下一行。
 *    用户原话「向右仍跳到别的行」—— 这几行用的正是横向 `LinearLayoutManager`，
 *    [BoundaryGridLayoutManager] 管不到它们。
 *
 * 为什么拆成两个子类而不是一个带 orientation 参数的类：
 * `LinearLayoutManager` 的 orientation 只能传 `HORIZONTAL` / `VERTICAL` 字面常量，
 * lint 的 `WrongConstant` 在 super 调用处看不到常量、会直接报错。
 * 两个子类各传一个字面量，既过 lint 也让调用点读起来更明确。
 *
 * 只拦「到头」的那一个方向，反向一律放行（否则用户会被困在列表里出不来）：
 * - 竖向：仅末项 ↓ 拦；↑ / ← / → 全放行
 * - 横向：仅末项 → 拦；← / ↑ / ↓ 全放行（行首 ← 可配出口）
 */
abstract class BaseBoundaryLinearLayoutManager(
    context: Context,
    orientation: Int,
) : LinearLayoutManager(context, orientation, false) {

    /** 到头时把焦点交给谁（可选）。没配就停在原地。 */
    var boundaryStartTarget: (() -> View?)? = null

    /** 子类声明自己是横向还是竖向（决定拦哪一侧） */
    protected abstract val horizontal: Boolean

    override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
        val endDirection = if (horizontal) View.FOCUS_RIGHT else View.FOCUS_DOWN
        if (direction == endDirection && isAtLast(focused)) return focused

        if (horizontal && direction == View.FOCUS_LEFT && isAtFirst(focused)) {
            return boundaryStartTarget?.invoke() ?: focused
        }
        return super.onInterceptFocusSearch(focused, direction)
    }

    private fun positionOfItem(focused: View): Int {
        var p: View? = focused
        while (p != null) {
            if (p.parent is RecyclerView) {
                return runCatching { getPosition(p!!) }.getOrDefault(-1)
            }
            p = p.parent as? View
        }
        return -1
    }

    private fun isAtLast(focused: View): Boolean {
        val last = itemCount - 1
        if (last < 0) return true
        return positionOfItem(focused) >= last
    }

    private fun isAtFirst(focused: View): Boolean = positionOfItem(focused) <= 0
}

/** 竖向单列（片库左栏）：末项 ↓ 停住，其余方向放行 */
class BoundaryLinearLayoutManager(context: Context) :
    BaseBoundaryLinearLayoutManager(context, VERTICAL) {
    override val horizontal: Boolean get() = false
}

/** 横向单行（首页影片行 / 近期历史 / 详情源与分段）：末项 → 停住，行首 ← 可配出口 */
class BoundaryHorizontalLayoutManager(context: Context) :
    BaseBoundaryLinearLayoutManager(context, HORIZONTAL) {
    override val horizontal: Boolean get() = true
}