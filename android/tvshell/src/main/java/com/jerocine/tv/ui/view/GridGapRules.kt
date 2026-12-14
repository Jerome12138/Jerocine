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

    /**
     * @return 该位置是否落在**最后一行**
     */
    fun isLastRow(position: Int, span: Int, itemCount: Int): Boolean {
        if (span <= 0 || itemCount <= 0) return false
        val remainder = itemCount % span
        val lastRowStart = itemCount - if (remainder == 0) span else remainder
        return position >= lastRowStart
    }

    /** 末列判定与项数无关：`(position+1) % span == 0` */
    fun isLastColumn(position: Int, span: Int): Boolean {
        if (span <= 0) return false
        return (position + 1) % span == 0
    }
}