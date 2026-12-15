package com.jerocine.tv.ui.view

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import com.jerocine.tv.R

/**
 * 自动换行的横向排列容器（2026-12-13）。
 *
 * 为什么需要它：详情页「评分 + 年份 + 分类 + 地区」这排 chip 数量不定（最多 6 颗），
 * 原先塞进普通横向 LinearLayout —— 它**永不换行**，总宽超过右栏可用宽度后
 * 就溢出到左侧海报上（右栏 clipChildren=false，于是真的压在海报上）。
 * 用户报的「图片放大后右边内容重叠」就是这条链路。
 *
 * 为什么不用 FlexboxLayout：为一个换行再引一个第三方依赖不划算，
 * 这里的布局需求只有「左到右排、超宽换行」这一条。
 *
 * 间距走令牌 [R.dimen.jc_chip_gap]（横）与 [R.dimen.jc_chip_gap]/2（行间），
 * 不在代码里写数字，和 chip 自身的尺寸同源。
 */
class JcFlowLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ViewGroup(context, attrs, defStyleAttr) {

    private val hGap: Int = resources.getDimensionPixelSize(R.dimen.jc_chip_gap)
    private val vGap: Int = hGap / 2

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxWidth = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight

        var rowWidth = 0
        var rowHeight = 0
        var totalHeight = 0

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            // 必须尊重子 View 自身的 layoutParams：一律用 UNSPECIFIED 会把
            // 「固定高 36dp 的 chip」测成文字实际高度（实测 41→约 20），换行判断随之失真。
            val lp = child.layoutParams
            val cwSpec = if (lp != null && lp.width >= 0) {
                MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY)
            } else {
                MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.AT_MOST)
            }
            val chSpec = if (lp != null && lp.height >= 0) {
                MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY)
            } else {
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            }
            child.measure(cwSpec, chSpec)
            val w = child.measuredWidth
            val h = child.measuredHeight
            val needed = if (rowWidth > 0) rowWidth + hGap + w else w
            if (rowWidth > 0 && needed > maxWidth) {
                // 换行
                totalHeight += rowHeight + vGap
                rowWidth = w
                rowHeight = h
            } else {
                rowWidth = needed
                rowHeight = maxOf(rowHeight, h)
            }
        }
        totalHeight += rowHeight

        val width = maxWidth + paddingLeft + paddingRight
        val height = totalHeight + paddingTop + paddingBottom
        setMeasuredDimension(
            resolveSize(width, widthMeasureSpec),
            resolveSize(height, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxWidth = r - l - paddingLeft - paddingRight
        var x = paddingLeft
        var y = paddingTop
        var rowHeight = 0

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val w = child.measuredWidth
            val h = child.measuredHeight
            val needed = if (x > paddingLeft) x + hGap + w else x + w
            if (x > paddingLeft && needed - paddingLeft > maxWidth) {
                // 换行
                y += rowHeight + vGap
                x = paddingLeft
                rowHeight = 0
            }
            val left = if (x > paddingLeft) x + hGap else x
            child.layout(left, y, left + w, y + h)
            x = left + w
            rowHeight = maxOf(rowHeight, h)
        }
    }
}