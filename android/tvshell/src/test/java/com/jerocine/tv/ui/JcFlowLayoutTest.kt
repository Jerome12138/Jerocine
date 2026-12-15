package com.jerocine.tv.ui

import android.content.Context
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.jerocine.tv.ui.view.JcFlowLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 自动换行容器（2026-12-13）。
 *
 * 防的是用户报过的「海报放大后右侧内容重叠」：chip 数量不定，普通横向容器不换行，
 * 总宽超右栏就溢出到海报上。这里锁两条：装得下就一行；装不下必须换行且不越界。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class JcFlowLayoutTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun chip(text: String, widthPx: Int): TextView = TextView(context).apply {
        this.text = text
        layoutParams = android.view.ViewGroup.LayoutParams(widthPx, 72)
    }

    private fun layout(widthPx: Int, vararg childWidths: Int): JcFlowLayout {
        val flow = JcFlowLayout(context)
        childWidths.forEachIndexed { i, w -> flow.addView(chip("chip$i", w)) }
        flow.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        flow.layout(0, 0, flow.measuredWidth, flow.measuredHeight)
        return flow
    }

    @Test
    fun `装得下时排成一行`() {
        // 3 颗 100px + 2 个 8px 间距 = 316 < 400
        val flow = layout(400, 100, 100, 100)
        assertEquals("应只有一行（4 个 chip 高度 72 + 上下 0）", 72, flow.measuredHeight)
        flow.getChildAt(1).let { assertEquals(0, it.top) }
        flow.getChildAt(2).let { assertEquals(0, it.top) }
    }

    @Test
    fun `装不下时换行且不越界`() {
        // 5 颗 100px 在 400px 宽里：一行最多 3 颗（100*3 + 8*2 = 316），4 颗会超
        val flow = layout(400, 100, 100, 100, 100, 100)
        assertTrue("必须换行：高度应大于单行", flow.measuredHeight > 72)
        // 任何子 View 的右边界都不得超过容器宽
        for (i in 0 until flow.childCount) {
            val c = flow.getChildAt(i)
            assertTrue("第 $i 个 chip 右边界 ${c.right} 超过容器 ${flow.measuredWidth}", c.right <= flow.measuredWidth)
        }
        // 第 4 颗必须落到第二行
        assertTrue("第 4 颗应在第二行", flow.getChildAt(3).top > 0)
    }
}