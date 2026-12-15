package com.jerocine.tv.ui.view

import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 卡片间距装饰器（2026-12-12）。
 *
 * 为什么要有它：此前每张卡在 `JcFilmCard.create()` 里自带 `marginEnd + marginBottom`，
 * **连最后一张也有** —— 于是「容器左边距 12dp，右边距 12+8=20dp；上边 12，下边 20」，
 * 横竖、左右、上下全不对称。用户反馈的「各类卡片都没对齐、左右上下间距不一致」即此。
 *
 * 这里改成只在**相邻项之间**留 gap，列表首尾不加：
 *   容器 padding 12（四边相等） + 卡片之间 8 + 列表首尾 0
 * → 四周看起来都是 12dp，卡片之间都是 8dp，完全对称。
 *
 * 横向列表（首页近期历史、详情相关推荐）同样适用：只在项与项之间留 gap。
 */
class CardGapDecoration(
    private val gapPx: Int,
    private val orientation: Orientation = Orientation.AUTO,
) : RecyclerView.ItemDecoration() {

    enum class Orientation { AUTO, HORIZONTAL, VERTICAL }

    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        val position = parent.getChildAdapterPosition(view)
        if (position == RecyclerView.NO_POSITION) {
            outRect.setEmpty()
            return
        }
        val lm = parent.layoutManager
        val horizontal = when (orientation) {
            Orientation.HORIZONTAL -> true
            Orientation.VERTICAL -> false
            // AUTO 必须同时认 GridLayoutManager 与横向 LinearLayoutManager：
            // 首页面板的影片行用的是横向 LinearLayoutManager，早先只判 Grid 会把它当竖向列表，
            // 间距被加到**底部**而不是右侧 → 三张卡紧贴、右侧还多剩一份 gap
            // （真机实测：卡宽 108.6dp 无间隙，右侧空出 16.7dp）。
            Orientation.AUTO -> when (lm) {
                is GridLayoutManager -> lm.orientation == RecyclerView.HORIZONTAL
                is androidx.recyclerview.widget.LinearLayoutManager ->
                    lm.orientation == RecyclerView.HORIZONTAL
                else -> false
            }
        }
        outRect.setEmpty()

        if (horizontal) {
            // 横向列表：只在项与项之间留 gap，最后一项右侧不留
            if (position != state.itemCount - 1) outRect.right = gapPx
            return
        }

        val spanCount = (lm as? GridLayoutManager)?.spanCount ?: 1
        if (spanCount <= 1) {
            // 纯竖列表：只在项与项之间留 gap
            if (position != state.itemCount - 1) outRect.bottom = gapPx
            return
        }
        // 网格：非末列留右侧 gap，非末行留下方 gap → 间距均匀且首尾不额外多出
        val column = position % spanCount
        if (column != spanCount - 1) outRect.right = gapPx
        // 末行判定：从该位置往后已无「下一行同一列」的项
        val hasNextRow = position + spanCount <= state.itemCount - 1
        if (hasNextRow) outRect.bottom = gapPx
    }
}