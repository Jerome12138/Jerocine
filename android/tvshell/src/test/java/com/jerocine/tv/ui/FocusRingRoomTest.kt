package com.jerocine.tv.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.jerocine.tv.R
import com.jerocine.tv.ui.view.CARD_FOCUS_SCALE
import com.jerocine.tv.ui.view.FocusOverflow
import com.jerocine.tv.ui.view.NavGapDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 「聚焦放大后的边必须落得下」——把 2026-12-15 用户报的两处裁切钉成不等式。
 *
 * 用户原话：
 * - 「首页顶部导航胶囊，子按钮聚焦的边框容易被外层边上的框截断部分」（第 2 条）
 * - 「片库页面，胶囊的放大焦点白边也容易被边缘裁剪部分」（第 6 条）
 *
 * 机理：聚焦时视图按 [CARD_FOCUS_SCALE] 等比放大，四周各多出 `size × (scale−1) / 2`；
 * 这段溢出**必须有地方落** —— 落在容器的 padding 里，或者容器都不裁切。
 * 所以这里读真实 dimens，断言「溢出量 ≤ 宿主给的 padding」，尺寸一改就会红。
 *
 * 这些是不等式而不是魔法数：它锁的是**关系**（溢出 ≤ 留白），不是某个具体 dp 值。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w960dp-h540dp-xhdpi")
class FocusRingRoomTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val res = context.resources
    private val density = res.displayMetrics.density

    private fun dp(id: Int): Int = res.getDimensionPixelSize(id)

    /** 单边溢出（与 PosterMetrics.focusOverflowPx 同口径：向上取整，宁可多留 1px） */
    private fun overflow(sizePx: Int): Int =
        Math.ceil(sizePx * (CARD_FOCUS_SCALE - 1) / 2.0).toInt()

    @Test
    fun `顶栏胶囊放大后的单边溢出 必须小于导航条自身的内距`() {
        val itemW = dp(R.dimen.jc_nav_item_width)
        val itemH = dp(R.dimen.jc_nav_item_height)
        val pad = dp(R.dimen.jc_home_nav_padding)
        val need = maxOf(overflow(itemW), overflow(itemH))
        assertTrue(
            "胶囊 $itemW×$itemH 放大后单边溢出 ${need}px，而导航条内距只有 ${pad}px —— 边框会被裁",
            need <= pad,
        )
    }

    @Test
    fun `胶囊之间的间隙是 2dp 且只在项间（末项右侧不加）`() {
        assertEquals("胶囊间隙令牌", (2 * density).toInt(), dp(R.dimen.jc_nav_item_gap))

        val rv = RecyclerView(context)
        rv.layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val tv = TextView(parent.context).apply { isFocusable = true }
                tv.layoutParams = RecyclerView.LayoutParams(120, 60)
                return object : RecyclerView.ViewHolder(tv) {}
            }

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit

            override fun getItemCount(): Int = 3
        }
        rv.addItemDecoration(NavGapDecoration(dp(R.dimen.jc_nav_item_gap)))
        rv.measure(
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY),
        )
        rv.layout(0, 0, 1000, 120)

        val gap = dp(R.dimen.jc_nav_item_gap)
        val a = rv.getChildAt(0)
        val b = rv.getChildAt(1)
        assertEquals("前两颗之间应有 gap", gap, b.left - a.right)
        val c = rv.getChildAt(2)
        assertEquals("第二三颗之间也应有 gap", gap, c.left - b.right)
        // 末项右侧不加 gap：整条内容宽 = 三项宽之和 + 两个 gap（不是三个）
        val first = rv.getChildAt(0)
        val last = rv.getChildAt(rv.childCount - 1)
        assertEquals(
            "末项右侧不应再加 gap（否则整条胶囊条会偏宽、居中后偏左）",
            first.width + b.width + last.width + gap * 2,
            last.right - first.left,
        )
    }

    @Test
    fun `片库左栏胶囊放大后的溢出 必须小于筛选列的内距与页面留白`() {
        val chipH = dp(R.dimen.jc_btn_h_sm)
        val need = overflow(chipH)
        val columnPad = dp(R.dimen.jc_focus_overflow_pad)
        assertTrue(
            "胶囊高 $chipH 放大后单边溢出 ${need}px，筛选列内距 ${columnPad}px 必须不小于它",
            need <= columnPad,
        )
        val pagePad = dp(R.dimen.jc_page_padding_horizontal)
        assertTrue("页面左留白必须不小于溢出（否则最左列的焦点白边会被屏幕边缘裁）", need <= pagePad)
    }

    @Test
    fun `行级容器放开裁切后 单颗按钮的放大溢出落在行内距里`() {
        // 真实行布局：分类页 section header（右侧一颗「更多」）
        val row = android.view.LayoutInflater.from(context)
            .inflate(R.layout.item_category_header, FrameLayout(context), false) as ViewGroup
        FocusOverflow.allowOverflowRow(row)
        assertFalse("行必须放开子级裁切", row.clipChildren)
        assertFalse("行必须放开 padding 裁切", row.clipToPadding)

        val more = row.findViewById<Button>(R.id.category_section_more)
        more.visibility = View.VISIBLE
        row.measure(
            View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(R.dimen.jc_category_header_h), View.MeasureSpec.EXACTLY),
        )
        row.layout(0, 0, 1200, row.measuredHeight)

        // 「更多」贴着行的内距边界（padding 就在按钮外侧），
        // 所以放大溢出的落点就是**行的 padding**：padding 必须盖得住溢出。
        val need = overflow(more.height)
        assertTrue(
            "「更多」高 ${more.height}px，放大单边溢出 ${need}px，而行的右内距只有 ${row.paddingRight}px",
            row.paddingRight >= need,
        )
        assertTrue(
            "行的下内距 ${row.paddingBottom}px 也必须 ≥ 溢出 ${need}px",
            row.paddingBottom >= need,
        )
    }
}