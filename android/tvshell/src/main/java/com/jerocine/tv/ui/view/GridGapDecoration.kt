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
class GridGapDecoration(
    private val gapPx: Int,
    /**
     * 是否让**每一项的宽度都相等**（2026-12-15）。
     *
     * 默认 false：末列不加右间距 → 末列会比同排其它项**宽出一个 gap**，
     * 右缘正好贴住容器边界（卡片网格要的就是这个，四边与页边距对齐）。
     *
     * 片库左栏的筛选胶囊需要 true：那里是"一排整齐的小按钮"，
     * 末颗宽出 8dp 会被一眼看出（用户报「右边 3 个标签尺寸、位置、间距都不对」）。
     * 开了之后末列也加右间距，于是所有胶囊同宽、同距，右缘留出与容器 padding 之和的空白。
     */
    private val uniformCells: Boolean = false,
) : RecyclerView.ItemDecoration() {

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

        // 行列判定抽到 GridGapRules（纯函数 + 用例）。**按真实跨度算**（2026-12-15）：
        // 上一条用 position % span，只对"每项跨度都是 1"成立；片库左栏混排了
        // 「组标题跨 4 列 + chip 占 1 列」之后全错位 —— 有的 chip 没右间距（与前一粒贴住），
        // 有的被误加下间距 → GridLayoutManager 把同行项拉伸到行高（胶囊一高一矮）。
        val lookup = lm.spanSizeLookup
        val itemSpan = lookup.getSpanSize(position)
        val isLastColumn = GridGapRules.isLastColumn(
            lookup.getSpanIndex(position, span),
            itemSpan,
            span,
        )
        // 跨满整行的条目（组标题 / 页脚）不吃右间距：它本来就顶到容器左右边界，
        // 再让出 gap 只会让标题窄一截、与下面的 chip 左右不齐。
        val fullRow = itemSpan >= span
        val isLastRow = GridGapRules.isLastRow(position, span, itemCount, lookup::getSpanSize)

        outRect.right = if (fullRow || (isLastColumn && !uniformCells)) 0 else gapPx
        outRect.bottom = if (isLastRow) 0 else gapPx
    }
}