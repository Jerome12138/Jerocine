package com.jerocine.tv.ui

import com.jerocine.tv.ui.view.GridGapRules
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 网格末行/末列判定（2026-12-14）。
 *
 * 挡的是用户实测到的现象：3 列、7 项（3n+1）时，倒数第 2、3 个胶囊比别的**高一截**。
 * 根因是末行判定写成 `position + span >= itemCount`，把第 2 行误认为末行 ——
 * 那一行里有的项没有下间距，GridLayoutManager 会把它们拉伸到行高。
 *
 * 这里按 3n / 3n+1 / 3n+2 三种项数把规则钉住。
 */
class GridGapRulesTest {

    @Test
    fun `整除时最后一行是完整的 span 个`() {
        // 6 项 3 列 → 末行 = 位置 3,4,5
        assertFalse(GridGapRules.isLastRow(2, 3, 6) { 1 })
        assertTrue(GridGapRules.isLastRow(3, 3, 6) { 1 })
        assertTrue(GridGapRules.isLastRow(5, 3, 6) { 1 })
    }

    @Test
    fun `3n+1 时末行只有一项 —— 这是变高的那个用例`() {
        // 7 项 3 列 → 末行 = 位置 6；位置 4、5 属于第 2 行，必须拿到下间距
        assertFalse("位置4 在第2行，不可是末行（否则同行被拉伸变高）", GridGapRules.isLastRow(4, 3, 7) { 1 })
        assertFalse(GridGapRules.isLastRow(5, 3, 7) { 1 })
        assertTrue(GridGapRules.isLastRow(6, 3, 7) { 1 })
    }

    @Test
    fun `3n+2 时末行有两项`() {
        // 8 项 3 列 → 末行 = 位置 6,7
        assertFalse(GridGapRules.isLastRow(5, 3, 8) { 1 })
        assertTrue(GridGapRules.isLastRow(6, 3, 8) { 1 })
        assertTrue(GridGapRules.isLastRow(7, 3, 8) { 1 })
    }

    @Test
    fun `末列与项数无关`() {
        assertTrue(GridGapRules.isLastColumn(2 % 3, 1, 3))
        assertFalse(GridGapRules.isLastColumn(3 % 3, 1, 3))
        assertTrue(GridGapRules.isLastColumn(5 % 3, 1, 3))
    }

    @Test
    fun `非法入参不抛`() {
        assertFalse(GridGapRules.isLastRow(0, 0, 10) { 1 })
        assertFalse(GridGapRules.isLastRow(0, 3, 0) { 1 })
        // span=0 时不做除法：直接返回 false
        assertFalse(GridGapRules.isLastColumn(0, 1, 0))
    }

    // ===================== 混排跨度（2026-12-15） =====================

    /**
     * 片库左栏的真实形态：组标题跨 4 列，chip 各占 1 列。
     * 用户报「右边 3 个标签的尺寸、位置、间距都不对了」——
     * 根因是旧判定按 position % span 算，混排后第 4 颗 chip 被当成行首。
     */
    @Test
    fun `混排时按真实跨度判末列`() {
        val span = 4
        // 位置 0 = 标题(跨 4)：占满整行 → 是末列
        assertTrue(GridGapRules.isLastColumn(0, 4, span))
        // 位置 1..4 = 4 颗 chip：只有第 4 颗(spanIndex=3)是末列
        assertFalse(GridGapRules.isLastColumn(0, 1, span))
        assertFalse(GridGapRules.isLastColumn(1, 1, span))
        assertFalse(GridGapRules.isLastColumn(2, 1, span))
        assertTrue(GridGapRules.isLastColumn(3, 1, span))
    }

    @Test
    fun `混排时按真实跨度判末行`() {
        // 真实形态（GridLayoutManager 的贪心填格）：
        //   行0 = 标题(跨 4，独占一行) / 行1 = chip ×3 / 行2 = 第二个标题 / 行3 = chip ×2
        val spans = intArrayOf(4, 1, 1, 1, 4, 1, 1)
        val at: (Int) -> Int = { spans[it] }
        for (i in 0..4) {
            assertFalse("pos=$i 后面还有行，不该是末行", GridGapRules.isLastRow(i, 4, spans.size, at))
        }
        for (i in 5..6) {
            assertTrue("pos=$i 在末行", GridGapRules.isLastRow(i, 4, spans.size, at))
        }
    }

    @Test
    fun `整行条目占满一行时 它就是末行（后面没有项）`() {
        val spans = intArrayOf(4, 1)
        val at: (Int) -> Int = { spans[it] }
        assertFalse(GridGapRules.isLastRow(0, 4, spans.size, at))
        assertTrue(GridGapRules.isLastRow(1, 4, spans.size, at))
    }
}