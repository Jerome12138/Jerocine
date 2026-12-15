package com.jerocine.tv.ui

import com.jerocine.tv.ui.view.FILTER_COLUMNS
import com.jerocine.tv.ui.view.filterRowsFor
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 片库左栏筛选组的「行数」计算（2026-12-15）。
 *
 * 回归的是这条真实缺陷：列数从 3 改成 4 之后，行数仍按 3 算 ⇒ 8 个选项算出 3 行、
 * 实际只排 2 行 ⇒ 每组容器高出一整行空白，用户看到「各筛选模块之间上下间距太大」。
 */
class FilterRowsTest {

    @Test
    fun `列数为 4 时按 4 个一行向上取整`() {
        assertEquals(0, filterRowsFor(0))
        assertEquals(1, filterRowsFor(1))
        assertEquals(1, filterRowsFor(4))
        assertEquals(2, filterRowsFor(5))
        assertEquals(2, filterRowsFor(8))
        assertEquals(3, filterRowsFor(9))
        assertEquals(3, filterRowsFor(12))
        assertEquals(4, filterRowsFor(13))
    }

    @Test
    fun `列数可覆盖（其它页面的 chip 网格）`() {
        assertEquals(2, filterRowsFor(6, columns = 3))
        assertEquals(1, filterRowsFor(6, columns = 6))
    }

    @Test
    fun `非法输入返回 0 而不是负数或抛错`() {
        assertEquals(0, filterRowsFor(-3))
        assertEquals(0, filterRowsFor(5, columns = 0))
    }

    @Test
    fun `当前列数是 4（改动前是 3，行数算法必须跟着列数走）`() {
        assertEquals(4, FILTER_COLUMNS)
        // 8 个选项：4 列 → 2 行（旧算法 (8+2)/3 = 3 行）
        assertEquals(2, filterRowsFor(8))
    }
}