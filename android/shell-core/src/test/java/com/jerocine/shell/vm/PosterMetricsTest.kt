package com.jerocine.shell.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 卡片几何计算（2026-12-08 视觉精修）。
 *
 * 这组用例锁的是「背景色块对不齐」的量化根因：**列宽变了、行高没跟着变**，
 * 面板色块就会在卡片下方空出一段。断言都带真实数值，不写「大于 0」这种废断言。
 */
class PosterMetricsTest {

    // 真机实测：2772×1280 @ 520dpi → 853×394dp；列表 padding 48dp×2，面板间隙 8dp×2，面板 padding 14dp×2
    private val deviceViewportDp = 853
    private val pagePaddingDp = 48
    private val panelGapDp = 8
    private val panelPaddingDp = 14
    private val cardGapDp = 16

    /** 首页单面板内容宽 */
    private fun panelInnerDp(viewportDp: Int): Int =
        (viewportDp - pagePaddingDp * 2 - panelGapDp * 2) / 2 - panelPaddingDp * 2

    @Test
    fun `3 列列宽 - 960dp 基准`() {
        // 960：屏 960 - 96 - 16 = 848 → 面板 424 → 内宽 396 → (396-48)/3 = 116
        val inner = panelInnerDp(960)
        assertEquals(396, inner)
        assertEquals(116, PosterMetrics.columnWidthPx(inner, 3, cardGapDp))
    }

    @Test
    fun `3 列列宽 - 853dp 真机`() {
        // 853：屏 853 - 96 - 16 = 741 → 面板 370（整除舍去）→ 内宽 342 → (342-48)/3 = 98
        val inner = panelInnerDp(deviceViewportDp)
        assertEquals(342, inner)
        assertEquals(98, PosterMetrics.columnWidthPx(inner, 3, cardGapDp))
    }

    @Test
    fun `3 列不溢出 - 列宽加间距必须装得下`() {
        for (viewport in intArrayOf(853, 960, 1280, 1920)) {
            val inner = panelInnerDp(viewport)
            val col = PosterMetrics.columnWidthPx(inner, 3, cardGapDp)
            assertTrue(
                "视口 ${viewport}dp：3 列 $(col * 3 + cardGapDp * 3)dp 不得超过内宽 ${inner}dp",
                col * 3 + cardGapDp * 3 <= inner,
            )
        }
    }

    @Test
    fun `卡片整高随列宽变化 - 固定行高必然空一块`() {
        val wide = PosterMetrics.cardHeightPx(116)   // 960dp 基准
        val narrow = PosterMetrics.cardHeightPx(98)  // 853dp 真机
        assertTrue("窄视口卡片必须更矮", narrow < wide)
        // 116 列宽：封面按「列宽−padding×2」=108，108×4/3=144；
        // 上4 + 下8 + 144 + gap4 + 标题22 + 副信息18 + 外边距8 = 208
        assertEquals(208, wide)
        // 98 列宽：封面 (98−8)=90，90×4/3=120；4+8+120+4+22+18+8 = 184
        assertEquals(184, narrow)
    }

    @Test
    fun `固定行高 238dp 在真机会空出 35dp 色块 - 这就是对不齐的量化证据`() {
        val card = PosterMetrics.cardHeightPx(98)          // 184
        val fixedRow = 238
        val rowTopPadding = 6
        val gap = fixedRow - (card + rowTopPadding)
        // 238 - (184+6) = 48：这就是真机上面板色块下方空出的那段高度
        assertEquals("固定行高比卡片实际高度多出的空白（dp）", 48, gap)
        // 反证：改成推导行高后，空白必须为 0
        val derived = PosterMetrics.rowHeightPx(98, rowTopPadding, fallbackPx = 238)
        assertEquals(0, derived - (card + rowTopPadding))
    }

    @Test
    fun `视口窄到算不出列宽时回退固定值 不塌成 0`() {
        assertEquals(238, PosterMetrics.rowHeightPx(0, 6, fallbackPx = 238))
        // 可用宽连间距都装不下（30 - 3×16 < 0）→ 返回 0，调用方沿用 XML
        assertEquals(0, PosterMetrics.columnWidthPx(30, 3, 16))
        assertEquals(0, PosterMetrics.cardHeightPx(0))
    }

    @Test
    fun `4 列页面对齐 - 演员 热榜 搜索`() {
        // 4 列时列表可用宽 = 屏宽 - 2×48（无面板）
        val available = 853 - 48 * 2      // 757
        val col = PosterMetrics.columnWidthPx(available, 4, cardGapDp)
        assertEquals((757 - 64) / 4, col) // 173
        assertTrue(col * 4 + cardGapDp * 4 <= available)
    }
}