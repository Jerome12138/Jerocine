package com.jerocine.tv.ui.view

import android.graphics.drawable.ColorDrawable
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import androidx.core.content.ContextCompat
import coil.load
import com.jerocine.player.R as PlayerR

/**
 * 占位 / 失败底色取自 player-core 的公共设计令牌.
 *
 * 本次资源收敛后, jc_glass_soft / jc_bg 只在 player-core 保留一份(壳里不再重复定义),
 * 而 AGP 的非传递 R 类下壳的 R 不含库资源, 因此这里改用库的 R 引用.
 */
/**
 * 海报加载（2026-12-13）。
 *
 * 缩放方式恒为 **centerCrop**（用户第 1 条）：海报位固定高宽，
 * 图太宽时按高度占满、裁掉左右多余部分 —— 与影片卡同一口径。
 *
 * 走过一段弯路：某部综艺封面是 270×216 横图，在 3:4 竖框里 centerCrop 会把主体放大
 * 约 2.4 倍，看起来「这张图特别大」，当时改成横图 fitCenter。用户随后明确不要那样：
 * 要的是**固定框 + 按高度占满裁剪**，不要留边、不要按宽度缩小。故恢复 centerCrop。
 */
fun ImageView.loadTvPoster(url: String, description: String?) {
    contentDescription = description
    scaleType = ScaleType.CENTER_CROP
    load(url) {
        size(360, 480)
        crossfade(false)
        placeholder(ColorDrawable(ContextCompat.getColor(context, PlayerR.color.jc_glass_soft)))
        error(ColorDrawable(ContextCompat.getColor(context, PlayerR.color.jc_glass_soft)))
    }
}

fun ImageView.loadTvBackdrop(url: String) {
    load(url) {
        size(960, 540)
        crossfade(false)
        placeholder(ColorDrawable(ContextCompat.getColor(context, PlayerR.color.jc_bg)))
        error(ColorDrawable(ContextCompat.getColor(context, PlayerR.color.jc_bg)))
    }
}
