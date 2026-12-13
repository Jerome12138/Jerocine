package com.jerocine.shell.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 卡片几何计算。
 *
 * 锁三件事：
 * 1. 列宽按 `(可用宽 − (列数−1)×间距) / 列数` 反算 —— 间距只算项与项之间，末列右侧不加；
 * 2. 卡片整高 = 上下内距（四边同值，×2）+ 封面 + 标题间距 + 标题 + 副信息，**不含任何外边距**；
 * 3. 「固定行高 vs 卡片实高」的差额必须被量化 —— 差额就是面板色块下方空出的那段。
 *
 * 数值基准（2026-12-12 收口后）：页边距 48、面板间距 12、面板内距 12、卡间距 8、卡内距 4。
 */
class PosterMetricsTest {

    // 真机实测：2772×1280 @520dpi → 853×394dp
    private val deviceViewportDp = 853
    private val pagePaddingDp = 48
    private val panelGapDp = 12
    private val panelPaddingDp = 12
    private val cardGapDp = 8

    /** 首页单面板内容宽（视口 − 两侧页边距 − 面板间距 − 本面板左右内距） */
    private fun panelInnerDp(viewportDp: Int): Int =
        (viewportDp - pagePaddingDp * 2 - panelGapDp) / 2 - panelPaddingDp * 2

    @Test
    fun `3 列列宽 - 960dp 基准`() {
        // 960：(960-96-12)/2 = 426 → 内宽 402 → (402-2×8)/3 = 128
        val inner = panelInnerDp(960)
        assertEquals(402, inner)
        assertEquals(128, PosterMetrics.columnWidthPx(inner, 3, cardGapDp))
    }

    @Test
    fun `3 列列宽 - 853dp 真机`() {
        // 853：(853-96-12)/2 = 372 → 内宽 348 → (348-16)/3 = 110
        val inner = panelInnerDp(deviceViewportDp)
        assertEquals(348, inner)
        assertEquals(110, PosterMetrics.columnWidthPx(inner, 3, cardGapDp))
    }

    @Test
    fun `3 列不溢位 - 列宽加间距必须装得下`() {
        for (viewport in intArrayOf(853, 960, 1280, 1920)) {
            val inner = panelInnerDp(viewport)
            val col = PosterMetrics.columnWidthPx(inner, 3, cardGapDp)
            val used = col * 3 + cardGapDp * 2 // gap 只有 (列数−1) 个
            assertTrue("视口 ${viewport}dp：3 列 ${used}dp 不得超过内宽 ${inner}dp", used <= inner)
        }
    }

    @Test
    fun `4 列页面对齐 - 演员 热榜 搜索`() {
        // 这些页是页级列表：可用宽 = 视口 − 两侧页边距
        val inner = deviceViewportDp - pagePaddingDp * 2 // 757
        assertEquals(757, inner)
        // (757 - 3×8)/4 = 183
        assertEquals(183, PosterMetrics.columnWidthPx(inner, 4, cardGapDp))
    }

    @Test
    fun `卡片整高随列宽变化`() {
        val wide = PosterMetrics.cardHeightPx(128)   // 960dp 基准
        val narrow = PosterMetrics.cardHeightPx(110) // 853dp 真机
        assertTrue("窄视口卡片必须更矮", narrow < wide)
        // 128 列宽：封面 (128−8)×4/3 = 160；4+4+160+8+22+18 −22 = 194
        assertEquals(194, wide)
        // 110 列宽：封面 (110−8)×4/3 = 136；4+4+136+8+22+18 −22 = 170
        assertEquals(170, narrow)
    }

    @Test
    fun `卡片四边内距相等且不含外边距`() {
        val col = 110
        val cover = PosterMetrics.coverHeightPx(col)
        // 卡片自身高 = 内距×2 + 封面 + 标题间距 + 标题 + 描述（片名常显在封面下方）
        val withPaddingOnly = PosterMetrics.CARD_PADDING_DP * 2 + cover +
            PosterMetrics.INFO_PADDING_V_DP * 2 + PosterMetrics.TITLE_HEIGHT_DP +
            PosterMetrics.META_HEIGHT_DP + PosterMetrics.INFO_OVERLAP_DP
        assertEquals(
            "cardHeightPx 必须只含卡片自身高度（四边内距 ×2 + 内容），不含外边距",
            withPaddingOnly,
            PosterMetrics.cardHeightPx(col),
        )
    }

    @Test
    fun `固定行高 238dp 在真机会空出一段色块 - 对不齐的量化证据`() {
        val card = PosterMetrics.cardHeightPx(110) // 144
        val fixedRow = 238
        val rowTopPadding = 6
        val gap = fixedRow - (card + rowTopPadding)
        // 238 − (144+6) = 88：固定行高比卡片实高多出的部分，就是面板色块下方空的那一段
        assertEquals("固定行高比卡片实际高度多出的空白（dp）", 62, gap)
        // 反证：改用推导行高后差额为 0
        val derived = PosterMetrics.rowHeightPx(110, rowTopPadding, fallbackPx = 238)
        assertEquals(0, derived - (card + rowTopPadding))
    }

    @Test
    fun `视口窄到算不出列宽时回退固定值 不塌成 0`() {
        assertEquals(238, PosterMetrics.rowHeightPx(0, 6, fallbackPx = 238))
        // 可用宽连间距都装不下 → 返回 0，调用方沿用 XML
        assertEquals(0, PosterMetrics.columnWidthPx(4, 3, 8))
        assertEquals(0, PosterMetrics.cardHeightPx(0))
    }
}