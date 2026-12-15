package com.jerocine.tv.ui.view

/**
 * 网格装饰器的行列判定（2026-12-14 抽出，纯函数可测）。
 *
 * **为什么抽出来**：`isLastRow` 原来写成 `position + span >= itemCount`，
 * 这在「项数正好是列数整数倍」时成立，在 3n+1 / 3n+2 时**误判**：
 * 7 项 3 列时 pos 4 被判成末行（不加下间距），而 pos 3 加了 ——
 * GridLayoutManager 会把同一行里「没加下间距」的项**拉伸到行高**，
 * 于是倒数第 2、3 个胶囊变成 40dp 高、其余 32dp（Robolectric 实测
 * heights=[32,32,32,32,40,40,32]，正是用户报的现象）。
 *
 * 正确规则：末行是**最后不满一行的那一段**；整除时最后一行是完整的 span 个。
 *   余数 = itemCount % span
 *   末行起点 = itemCount - (余数 == 0 ? span : 余数)
 */
internal object GridGapRules {

    // ===== 2026-12-15：跨度不全是 1 的网格（标题跨整行 + 内容占 1 列） =====

    /**
     * 末列判定（**按真实跨度**）：`spanIndex + 本项跨度 >= 总列数`。
     *
     * 上一条按 `position % span` 算，在「有整行条目混排」时全错位 ——
     * 片库左栏改成「组标题跨 4 列 + chip 各占 1 列」之后，
     * 第 4 颗 chip 被当成「行首」（没加左/右间距）而与前一粒**贴在一起**，
     * 另一些项被误加下间距 → GridLayoutManager 把同行项拉伸 → 胶囊一高一矮。
     * 用户报的「右边 3 个标签的尺寸、位置、间距都不对了」就是这个。
     */
    fun isLastColumn(spanIndex: Int, itemSpanSize: Int, span: Int): Boolean {
        if (span <= 0) return false
        return spanIndex + itemSpanSize >= span
    }

    /**
     * 末行判定（**按真实跨度**）：模拟贪心填格，比较「该项所在行」与「最后一行」。
     *
     * 上一条按 `itemCount % span` 反推末行起点，同样只在每项跨度都是 1 时成立。
     *
     * @param spanSizeAt 各位置的跨度（传 `SpanSizeLookup::getSpanSize`）
     */
    fun isLastRow(position: Int, span: Int, itemCount: Int, spanSizeAt: (Int) -> Int): Boolean {
        if (span <= 0 || itemCount <= 0 || position < 0 || position >= itemCount) return false
        var row = 0
        var remaining = span
        var posRow = -1
        for (i in 0 until itemCount) {
            val size = spanSizeAt(i).coerceIn(1, span)
            if (remaining == 0) { // 上一行填满 → 开新行
                row++
                remaining = span
            }
            if (size > remaining) { // 本行剩余放不下 → 换行
                row++
                remaining = span
            }
            if (i == position) posRow = row
            remaining -= size
        }
        return posRow == row
    }
}