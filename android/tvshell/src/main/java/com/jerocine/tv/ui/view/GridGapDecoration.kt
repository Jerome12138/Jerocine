package com.jerocine.tv.ui.view

import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 网格布局的**双向**间距装饰器（2026-12-13）。
 *
 * 与 [CardGapDecoration] 的区别：后者只处理单方向（横向行或竖向列表），
 * 而片库左栏的筛选项是 `GridLayoutManager(3)` 的**二维网格** ——
 * 用户要求「按钮上下左右之间间隙都要留出来」，两个方向都得处理。
 *
 * 只加在**项与项之间**，四周不加：
 * - 右间距：只有非末列才加（末列再加会把右缘顶出一截，正是之前反复修的那个问题）
 * - 下间距：只有非末行才加
 * 这样容器自身的 padding 就是唯一的外边距，网格四边与行列间距都均匀。
 */
class GridGapDecoration(private val gapPx: Int) : RecyclerView.ItemDecoration() {

    override fun getItemOffsets(
        outRect: Rect,
        view: View,
        parent: RecyclerView,
        state: RecyclerView.State,
    ) {
        val position = parent.getChildAdapterPosition(view)
        if (position == RecyclerView.NO_POSITION) return
        val lm = parent.layoutManager as? GridLayoutManager ?: return
        val span = lm.spanCount.coerceAtLeast(1)
        val itemCount = state.itemCount
        if (itemCount <= 0) return

        val column = position % span
        val isLastColumn = column == span - 1
        // 末行判定：从当前位置往下走 span 个就到底 → 它是最后一行
        val isLastRow = position + span >= itemCount

        outRect.right = if (isLastColumn) 0 else gapPx
        outRect.bottom = if (isLastRow) 0 else gapPx
    }
}