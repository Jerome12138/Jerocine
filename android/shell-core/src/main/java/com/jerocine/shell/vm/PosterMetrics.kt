package com.jerocine.shell.vm

/**
 * 卡片/行的几何计算（2026-12-08 视觉精修）。
 *
 * 为什么单独抽出来：首页面板、分类库、演员、热榜、搜索都用同一套「按列数反算列宽」的
 * 卡片，而行高是否等于卡片实际高度，决定了「面板色块里会不会空一块」——真机上
 * 固定行高 238dp 配上 3 列后只有约 176dp 的卡片，底部就空出 60dp 的色块，
 * 左右两个面板一起出现，看起来就是「背景色块对不齐」。
 *
 * 纯逻辑、不依赖 Android：让布局、骨架屏、单测三方算同一个数，而不是各写一份常量。
 */
object PosterMetrics {

    /** 卡片内部 padding（item_poster.xml 的 android:padding，四边相同） */
    /**
     * 卡片内距（2026-12-13 归零）：白框要贴着图片边缘，4dp 内距会在白边与图片之间留一条缝。
     * 卡片之间的间距由 CardGapDecoration 单独负责，不靠这个内距。
     */
    const val CARD_PADDING_DP = 0

    /** 封面宽高比 3:4（对齐 web .jc-tv-card .poster aspect-ratio:3/4） */
    const val COVER_RATIO = 4.0 / 3.0

    /** 标题上间距（dimen jc_poster_title_gap，web .name margin-top 8px） */
    const val TITLE_GAP_DP = 4

    /** 标题行高度（dimen jc_poster_title_height，固定值 —— 文本高度不可预测就算不准行高） */
    const val TITLE_HEIGHT_DP = 20

    /** 副信息行高度（dimen jc_poster_meta_height） */
    const val META_HEIGHT_DP = 16

    /**
     * 白底信息块压住海报的高度（负值 = 上移）。
     * 与 dimen `jc_film_info_overlap_neg` 同源；卡片总高要把这段「被压住的部分」扣掉。
     */
    const val INFO_OVERLAP_DP = -22

    /**
     * 白底信息块的上下内距（dimen jc_space_1 = 4dp，上下各一）。
     * Robolectric 实测比「不含内距」的公式多 4dp，说明这里必须计入。
     */
    const val INFO_PADDING_V_DP = 2

    /**
     * 卡片**之间**的间距（dimen jc_poster_grid_gap）。
     *
     * 不参与 cardHeightPx：间距由 `CardGapDecoration` 只加在项与项之间，
     * 卡片自身不带外边距 —— 否则最后一张会把右/下顶成两倍，四边就不对称。
     */
    const val CARD_GAP_DP = 8

    /**
     * 按列数反算每列宽。
     *
     * @param availablePx 列表可用宽（已扣掉列表自身 padding）
     * @param spanCount 列数
     * @param gapPx 相邻卡片间距
     * @return 每列像素宽；可用宽不够分时返回 0（调用方沿用 XML 尺寸）
     *
     * gap 只有 (列数-1) 个：间距由装饰器加在「项与项之间」，末列右侧不加，
     * 所以容器右内边距就是唯一的右边距（与左边一致）。
     */
    fun columnWidthPx(availablePx: Int, spanCount: Int, gapPx: Int): Int {
        if (spanCount <= 0) return 0
        val usable = availablePx - (spanCount - 1) * gapPx
        if (usable <= 0) return 0
        return usable / spanCount
    }

    /**
     * 焦点放大后，单边**多出来的像素**（2026-12-15）。
     *
     * 卡片聚焦时整卡按 [scale] 等比放大，缩放轴心是中心 ⇒ 四周各多出
     * `size × (scale − 1) / 2`。这段溢出必须**有地方落**，否则最外列/最外行会被
     * 列表或祖先容器的边界裁掉（用户实测：「片库影片卡放大后左边被裁」「热榜左右边缘被切掉」）。
     *
     * 调用方拿它去补列表的 padding：padding 一旦 ≥ 这个值，放大就永远发生在列表**内部**，
     * 与祖先有没有 clipChildren、页面留白有多少都无关 —— 这是不依赖外层容器的兜底。
     *
     * 向上取整（ceil）：少 1px 就会被裁掉 1px 的白框，宁可多留 1px 空白。
     *
     * @param sizePx 卡片在该方向上的原始尺寸（横向溢出传列宽，纵向传卡片高）
     * @param scale 聚焦放大倍数
     */
    fun focusOverflowPx(sizePx: Int, scale: Float): Int {
        if (sizePx <= 0 || scale <= 1f) return 0
        return kotlin.math.ceil(sizePx * (scale - 1f) / 2f).toInt()
    }

    /**
     * 封面宽 = 列宽 − 两侧 padding（封面在卡片里是 match_parent）。
     *
     * ⚠️ 这里不能直接用列宽：`PosterAdapter.applyItemSizing` 给封面设的高度是
     * `(列宽 − padding×2) × 比例`，两处口径不一致就会让行高超标、色块底部又空一条。
     * 这正是 Robolectric 几何测试抓到的真实偏差（98dp 列宽时差 11dp）。
     */
    fun coverWidthPx(columnWidthPx: Int): Int {
        if (columnWidthPx <= 0) return 0
        val inner = columnWidthPx - CARD_PADDING_DP * 2
        return if (inner > 0) inner else 0
    }

    /** 封面高度 = 封面实际宽 × 比例（封面宽 = 列宽 − padding×2） */
    fun coverHeightPx(columnWidthPx: Int): Int {
        val w = coverWidthPx(columnWidthPx)
        if (w <= 0) return 0
        return (w * COVER_RATIO).toInt()
    }

    /**
     * 卡片整高 = 封面 + 图下片名那一行。
     *
     * 2026-12-13 最终形态（用户第 5 条）：
     * - 未选中：海报 + 图下白字片名。**不预留描述高度**，卡片更矮；
     * - 选中：白底信息块从底部浮出（`layout_gravity=bottom`），压住海报下沿并盖住片名行。
     *   它是**浮层、不参与纵向累加**，所以切换选中态时卡片高度恒定，列表不会跳。
     *
     * 不含任何外边距：项与项之间的间距由 CardGapDecoration 提供，行高只表示卡片自身高度。
     */
    fun cardHeightPx(columnWidthPx: Int): Int {
        val cover = coverHeightPx(columnWidthPx)
        if (cover <= 0) return 0
        // 2026-12-13 第 6 条回到「片名常显、描述仅聚焦可见」：
        // 标题与描述都在卡片根层（不在浮层里），所以两者都计入卡高。
        // 描述用 INVISIBLE 占位 → 高度恒定，聚焦时不会让列表项变高。
        // 2026-12-13：片名/描述移进压在海报下沿的白底块，所以还要减去那块的上移量。
        // 2026-12-13 第 5 条：卡片高 = 海报 + **图下片名那一行**。
        // 未选中时不预留描述高度；选中后白底块是浮层（layout_gravity=bottom），
        // 不参与纵向累加 —— 所以切换选中态时卡片高度恒定，列表不会跳。
        return CARD_PADDING_DP * 2 + cover + TITLE_GAP_DP + TITLE_HEIGHT_DP
    }

    /**
     * 行高 = 卡片整高 + 行内顶部留白（面板里 poster 行的 paddingTop）。
     * 视口窄到算不出列宽时，回退到 dimen 的固定值（不能返回 0 —— 那会让列表塌成一条线）。
     */
    fun rowHeightPx(columnWidthPx: Int, rowPaddingTopPx: Int, fallbackPx: Int): Int {
        val card = cardHeightPx(columnWidthPx)
        if (card <= 0) return fallbackPx
        return card + rowPaddingTopPx
    }
}