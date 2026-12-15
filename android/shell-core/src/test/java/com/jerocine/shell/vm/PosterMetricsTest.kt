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

    // ==================== 聚焦放大的溢出量（2026-12-15） ====================

    /**
     * 放大溢出必须**由列表自己兜住**，否则最外列的白框会被祖先容器裁掉
     * （用户实测：「片库影片卡放大后左边被裁」「热榜左右边缘被切掉」）。
     *
     * 这里锁死口径：单边溢出 = ceil(尺寸 × (倍数 − 1) / 2)，向上取整 ——
     * 少 1px 就会露出 1px 的裁切口，宁可多留。
     */
    @Test
    fun `放大溢出 - 1920 屏 4 列卡片`() {
        // 热榜真机实测列宽 274px、卡片高 429px
        assertEquals(7, PosterMetrics.focusOverflowPx(274, 1.05f))
        assertEquals(11, PosterMetrics.focusOverflowPx(429, 1.05f))
    }

    @Test
    fun `放大溢出 - 边界条件`() {
        assertEquals(0, PosterMetrics.focusOverflowPx(0, 1.05f))
        assertEquals(0, PosterMetrics.focusOverflowPx(200, 1f))
        assertEquals(0, PosterMetrics.focusOverflowPx(200, 0.9f))
        // 恰好整除时向上取整不会多给：100 × 0.05 / 2 = 2.5 → 3
        assertEquals(3, PosterMetrics.focusOverflowPx(100, 1.05f))
    }

    /**
     * 回归防线：把「列表必须补的横向 padding」与「列宽」放在同一个不等式里断言 ——
     * 卡片放大后就**不再超出 cell**，所以任何祖先怎么裁都切不到白框。
     */
    @Test
    fun `补了溢出 padding 之后 放大不超出 cell`() {
        val columns = 4
        val available = 1200
        val col = PosterMetrics.columnWidthPx(available, columns, cardGapDp)
        val overflow = PosterMetrics.focusOverflowPx(col, 1.05f) + 1
        // 放大后单边多出 col × 0.05 / 2，必须 ≤ 预留的 padding
        val grown = col + col * 0.05f / 2f
        assertTrue(
            "列宽 $col 放大 5% 后单边多出 ${col * 0.025f}px，预留 $overflow px 必须够",
            grown - col <= overflow,
        )
    }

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
        // 128 列宽：封面 128×4/3=170；卡片高 = 0(内距)+170+4(片名间距)+20(片名行) = 194
        // 白底信息块是 layout_gravity=bottom 的浮层，不参与纵向累加
        assertEquals(194, wide)
        // 110 列宽：146+4+20 = 170
        assertEquals(170, narrow)
    }

    @Test
    fun `卡片四边内距相等且不含外边距`() {
        val col = 110
        val cover = PosterMetrics.coverHeightPx(col)
        // 卡片自身高 = 内距×2 + 封面 + 标题间距 + 标题 + 描述（片名常显在封面下方）
        // 卡片自身高 = 封面 + 片名行（内距已归零；描述不占位，选中时才浮出）
        val withPaddingOnly = PosterMetrics.CARD_PADDING_DP * 2 + cover +
            PosterMetrics.TITLE_GAP_DP + PosterMetrics.TITLE_HEIGHT_DP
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