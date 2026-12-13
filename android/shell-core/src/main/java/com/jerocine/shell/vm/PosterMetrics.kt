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
    const val CARD_PADDING_DP = 4

    /** 封面宽高比 3:4（对齐 web .jc-tv-card .poster aspect-ratio:3/4） */
    const val COVER_RATIO = 4.0 / 3.0

    /** 标题上间距（dimen jc_poster_title_gap，web .name margin-top 8px） */
    const val TITLE_GAP_DP = 4

    /** 标题行高度（dimen jc_poster_title_height，固定值 —— 文本高度不可预测就算不准行高） */
    const val TITLE_HEIGHT_DP = 22

    /** 副信息行高度（dimen jc_poster_meta_height） */
    const val META_HEIGHT_DP = 18

    /** 卡片**下内边距**（dimen jc_poster_card_padding_bottom）：文字末行下方的呼吸空间 */
    const val CARD_PADDING_BOTTOM_DP = 8

    /** 卡片底边距（dimen jc_poster_card_margin_bottom）—— 计入行占位高 */
    const val CARD_MARGIN_BOTTOM_DP = 8

    /**
     * 按列数反算每列宽。
     *
     * @param availablePx 列表可用宽（已扣掉列表自身 padding）
     * @param spanCount 列数
     * @param gapPx 相邻卡片间距
     * @return 每列像素宽；可用宽不够分时返回 0（调用方沿用 XML 尺寸）
     *
     * 间距按「列数」而不是「列数-1」算：每张卡都带右间距（item_poster 的 marginEnd），
     * 最后一列的多余间距正好让内容与面板右内边距对齐，不会贴边。
     */
    fun columnWidthPx(availablePx: Int, spanCount: Int, gapPx: Int): Int {
        if (spanCount <= 0) return 0
        val usable = availablePx - spanCount * gapPx
        if (usable <= 0) return 0
        return usable / spanCount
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
     * 卡片整高 = 上下 padding + 封面 + 标题间距 + 标题 + 副信息 + 底边距。
     *
     * 行高直接取这个值，色块高度就等于卡片高度，不会再空出一段。
     * 注意底边距也计入 —— 它占了 RecyclerView 里的实际竖向空间。
     */
    fun cardHeightPx(columnWidthPx: Int): Int {
        val cover = coverHeightPx(columnWidthPx)
        if (cover <= 0) return 0
        // 上 padding + 下内边距**不相等**（下比上多），不能再用 ×2
        return CARD_PADDING_DP + CARD_PADDING_BOTTOM_DP + cover + TITLE_GAP_DP +
            TITLE_HEIGHT_DP + META_HEIGHT_DP + CARD_MARGIN_BOTTOM_DP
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