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
        assertFalse(GridGapRules.isLastRow(2, 3, 6))
        assertTrue(GridGapRules.isLastRow(3, 3, 6))
        assertTrue(GridGapRules.isLastRow(5, 3, 6))
    }

    @Test
    fun `3n+1 时末行只有一项 —— 这是变高的那个用例`() {
        // 7 项 3 列 → 末行 = 位置 6；位置 4、5 属于第 2 行，必须拿到下间距
        assertFalse("位置4 在第2行，不可是末行（否则同行被拉伸变高）", GridGapRules.isLastRow(4, 3, 7))
        assertFalse(GridGapRules.isLastRow(5, 3, 7))
        assertTrue(GridGapRules.isLastRow(6, 3, 7))
    }

    @Test
    fun `3n+2 时末行有两项`() {
        // 8 项 3 列 → 末行 = 位置 6,7
        assertFalse(GridGapRules.isLastRow(5, 3, 8))
        assertTrue(GridGapRules.isLastRow(6, 3, 8))
        assertTrue(GridGapRules.isLastRow(7, 3, 8))
    }

    @Test
    fun `末列与项数无关`() {
        assertTrue(GridGapRules.isLastColumn(2, 3))
        assertFalse(GridGapRules.isLastColumn(3, 3))
        assertTrue(GridGapRules.isLastColumn(5, 3))
    }

    @Test
    fun `非法入参不抛`() {
        assertFalse(GridGapRules.isLastRow(0, 0, 10))
        assertFalse(GridGapRules.isLastRow(0, 3, 0))
        assertFalse(GridGapRules.isLastColumn(0, 0))
    }
}