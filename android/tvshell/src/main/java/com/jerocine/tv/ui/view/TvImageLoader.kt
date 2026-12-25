package com.jerocine.tv.ui.view

import android.graphics.drawable.ColorDrawable
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import androidx.core.content.ContextCompat
import coil.load
import com.jerocine.player.R as PlayerR
import com.jerocine.player.ui.JcVisual
import com.jerocine.shell.motion.VisualTier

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
/** LITE 档海报加载尺寸降一档(2026-12-25 低配分档): 解码/内存压力下降, 版式不变(仍 centerCrop)。 */
fun posterSizeFor(lite: Boolean): Pair<Int, Int> = if (lite) 240 to 320 else 360 to 480

/** LITE 档横图加载尺寸降一档。 */
fun backdropSizeFor(lite: Boolean): Pair<Int, Int> = if (lite) 640 to 360 else 960 to 540

fun ImageView.loadTvPoster(url: String, description: String?) {
    contentDescription = description
    scaleType = ScaleType.CENTER_CROP
    val (w, h) = posterSizeFor(JcVisual.currentTier() == VisualTier.LITE)
    load(url) {
        size(w, h)
        crossfade(false)
        placeholder(ColorDrawable(ContextCompat.getColor(context, PlayerR.color.jc_glass_soft)))
        error(ColorDrawable(ContextCompat.getColor(context, PlayerR.color.jc_glass_soft)))
    }
}

fun ImageView.loadTvBackdrop(url: String) {
    val (w, h) = backdropSizeFor(JcVisual.currentTier() == VisualTier.LITE)
    load(url) {
        size(w, h)
        crossfade(false)
        placeholder(ColorDrawable(ContextCompat.getColor(context, PlayerR.color.jc_bg)))
        error(ColorDrawable(ContextCompat.getColor(context, PlayerR.color.jc_bg)))
    }
}
