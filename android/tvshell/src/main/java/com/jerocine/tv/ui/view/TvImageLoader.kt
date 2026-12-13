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
 * 海报加载（2026-12-13 修「某部影片海报看起来特别大」）。
 *
 * 源站部分综艺封面是 270×216 横图，而海报位是 3:4 竖框 —— centerCrop 会把横图
 * 裁到只剩中间一竖条、主体放大约 2.4 倍。这里在**加载成功后按实际比例**改缩放方式：
 * 竖图 centerCrop（填满），横图 fitCenter（完整显示，不做主体放大）。
 *
 * 每次 load 前先复位成 CENTER_CROP：ViewHolder 复用时若沿用上一张横图的 fitCenter，
 * 占位阶段会先出现白边再跳成填满。
 */
fun ImageView.loadTvPoster(url: String, description: String?) {
    contentDescription = description
    scaleType = ScaleType.CENTER_CROP
    load(url) {
        size(360, 480)
        crossfade(false)
        placeholder(ColorDrawable(ContextCompat.getColor(context, PlayerR.color.jc_glass_soft)))
        error(ColorDrawable(ContextCompat.getColor(context, PlayerR.color.jc_glass_soft)))
        listener(onSuccess = { _, result ->
            val d = result.drawable
            scaleType = if (com.jerocine.shell.vm.PosterFit.isLandscape(d.intrinsicWidth, d.intrinsicHeight)) {
                ScaleType.FIT_CENTER
            } else {
                ScaleType.CENTER_CROP
            }
        })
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
