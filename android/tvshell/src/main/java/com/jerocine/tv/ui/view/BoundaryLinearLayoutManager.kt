package com.jerocine.tv.ui.view

import android.content.Context
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 单行/单列列表的焦点跨容器交接（2026-12-14 首版；2026-12-15 改为统一规则）。
 *
 * 覆盖两种场景：
 *
 * **1. 竖向单列**（片库左栏筛选列，[BoundaryLinearLayoutManager]）
 * **2. 横向单行**（首页「近期历史」、影片行、详情源与分段，[BoundaryHorizontalLayoutManager]）
 *
 * 为什么拆成两个子类而不是一个带 orientation 参数的类：
 * `LinearLayoutManager` 的 orientation 只能传 `HORIZONTAL` / `VERTICAL` 字面常量，
 * lint 的 `WrongConstant` 在 super 调用处看不到常量、会直接报错。
 *
 * 交接规则与网格完全一致（见 [BoundaryFocus]）：本列表在这个方向上还有下一项就交回框架，
 * 到头了就只在**列表之外**找下一个 —— 因此本版把上一版那四个开关
 * （`blockEndRight` / `blockEndDown` / `boundaryEndTarget` / `boundaryStartTarget`）全部删掉：
 * "到头就换组，实在没有才停"对所有容器都成立，不需要逐处表态。
 */
abstract class BaseBoundaryLinearLayoutManager(
    context: Context,
    orientation: Int,
) : LinearLayoutManager(context, orientation, false) {

    /** 子类声明自己是横向还是竖向（决定"下一个"是 → 还是 ↓） */
    protected abstract val horizontal: Boolean

    override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
        val position = positionOfItem(focused)
        if (position < 0) return null

        val endDirection = if (horizontal) View.FOCUS_RIGHT else View.FOCUS_DOWN
        val startDirection = if (horizontal) View.FOCUS_LEFT else View.FOCUS_UP

        return when {
            // 到头：本列表已经没有下一项 → 换到列表外的相邻容器；外面也没有才停住
            direction == endDirection && position >= itemCount - 1 ->
                BoundaryFocus.outside(focused, direction) ?: focused

            // 到头（反向）：外面有东西就交出去，没有就交回框架（列表内反走一行是正常的）
            direction == startDirection && position <= 0 ->
                BoundaryFocus.outside(focused, direction)

            // 横向行的「上下」是跨行：本列表里没有上下邻居，直接在行外找
            !horizontal && direction != endDirection && direction != startDirection ->
                BoundaryFocus.outside(focused, direction)

            else -> null
        }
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
}

/** 竖向单列（片库左栏筛选列） */
class BoundaryLinearLayoutManager(context: Context) :
    BaseBoundaryLinearLayoutManager(context, VERTICAL) {
    override val horizontal: Boolean get() = false
}

/** 横向单行（首页影片行 / 近期历史 / 详情源与分段） */
class BoundaryHorizontalLayoutManager(context: Context) :
    BaseBoundaryLinearLayoutManager(context, HORIZONTAL) {
    override val horizontal: Boolean get() = true
}