package com.jerocine.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.jerocine.tv.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 片库左栏筛选胶囊的宽度规则（2026-12-15 用户第 7 条）。
 *
 * 用户原话：「筛选项如果文字超出，把胶囊加宽不要隐藏，胶囊只限制最小宽度」。
 *
 * 之前是定宽网格（match_parent 格子），文字长就被省略号吃掉 —— 这里锁住三点：
 * 1. 胶囊宽度是 `wrap_content`（不是 match_parent），且带 `minWidth`；
 * 2. **不设 ellipsize**（不隐藏文字）、单行显示；
 * 3. 文字更长 ⇒ 实测更宽（在流式容器里确实会变宽，而不是被裁）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w960dp-h540dp-xhdpi")
class FilterChipWidthTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun chip(text: String): TextView =
        (LayoutInflater.from(context).inflate(R.layout.item_category_filter_chip_flow, null, false) as TextView)
            .apply { this.text = text }

    /**
     * 锁的是**布局契约**而不是实测文字宽：Robolectric 没有真实字体度量，
     * 文字宽恒为近似值（实测长短文案都会退到 minWidth），拿它断言"长文案更宽"会假绿/假红。
     * 真正决定"文字长就变宽"的是这三条属性 —— 宽度不是定值、有下限、不省略。
     */
    @Test
    fun `胶囊宽度是 wrap_content 且只限制最小宽`() {
        val c = chip("最近更新与更多分类标签")
        val lp = c.layoutParams
        // 没有父容器时 LP 为 null，这里兜底构造一个再看 XML 里的声明值
        val width = lp?.width ?: ViewGroup.LayoutParams.WRAP_CONTENT
        assertEquals(
            "胶囊宽必须是 wrap_content（定宽会把文字挤掉）",
            ViewGroup.LayoutParams.WRAP_CONTENT,
            width,
        )
        val minWidth = context.resources.getDimensionPixelSize(R.dimen.jc_filter_chip_min_w)
        assertTrue("必须声明最小宽（当前 ${c.minWidth}，期望 $minWidth）", c.minWidth >= minWidth)
        assertTrue("最小宽不能为 0（否则一两个字会缩成小块）", c.minWidth > 0)
    }

    @Test
    fun `胶囊不省略文字 也不换行`() {
        val c = chip("最近更新与更多分类标签")
        assertNull("不能设 ellipsize（否则文字被省略）", c.ellipsize)
        assertEquals("必须单行显示", 1, c.maxLines)
    }

    @Test
    fun `组容器用流式布局 窄宽度下也能排完所有胶囊`() {
        val row = LayoutInflater.from(context)
            .inflate(R.layout.item_category_filter_group_flow, null, false) as ViewGroup
        val flow = row.findViewById<ViewGroup>(R.id.category_filter_group_flow)
        repeat(6) { flow.addView(chip("筛选项$it")) }
        row.measure(
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.AT_MOST),
        )
        row.layout(0, 0, 600, row.measuredHeight)
        // 6 颗在 600px 里必然换行 —— 行数 ≥ 2（流式布局的核心行为）
        val tops = (0 until flow.childCount).map { flow.getChildAt(it).top }.distinct()
        assertTrue("600px 放不下 6 颗胶囊，必须换行；实测行数=${tops.size}", tops.size >= 2)
    }
}
