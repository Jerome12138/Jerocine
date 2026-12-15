package com.jerocine.tv.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.jerocine.tv.ui.view.GridGapDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 网格间距装饰器在「跨度混排」下的几何（2026-12-15）。
 *
 * 复现用户报的现象：片库左栏改成「组标题跨 4 列 + chip 各占 1 列」后，
 * 排序组右边 3 颗标签的尺寸、位置、间距都不对 —— 第 4 颗被当成行首、
 * 与前一粒贴住，另一些项被加上多余下间距后被 GridLayoutManager 拉伸变高。
 *
 * 这里用真实 RecyclerView 布局，把「同行 chip 等宽 / 间距均匀 / 等高」钉死。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w960dp-h540dp-xhdpi")
class GridGapDecorationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val span = 4
    private val gapPx = 16 // 8dp @xhdpi

    private class Holder(v: View) : RecyclerView.ViewHolder(v)

    /** 0 = 跨整行的标题，1 = 占 1 列的 chip */
    private fun build(mixed: List<Int>, widthPx: Int = 600): RecyclerView {
        val rv = RecyclerView(context)
        val adapter = object : RecyclerView.Adapter<Holder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
                val tv = TextView(parent.context).apply { isFocusable = true }
                tv.layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    if (viewType == 0) 64 else 96, // 标题高 64px、chip 高 96px（固定值，便于断言）
                )
                tv.text = "x"
                return Holder(tv)
            }

            override fun onBindViewHolder(holder: Holder, position: Int) = Unit

            override fun getItemViewType(position: Int): Int = mixed[position]

            override fun getItemCount(): Int = mixed.size
        }
        val lm = GridLayoutManager(context, span)
        // mixed[i] 表示**该行的类型**：0 = 跨整行标题，1 = 占 1 列 chip。
        // 跨度 = 4（标题）或 1（chip）—— 别把类型值直接当跨度用（0 跨度会让标题量成 0 宽）。
        lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int = if (mixed[position] == 0) span else 1
        }
        rv.layoutManager = lm
        rv.addItemDecoration(GridGapDecoration(gapPx, uniformCells = true))
        rv.adapter = adapter
        rv.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY),
        )
        rv.layout(0, 0, widthPx, 2000)
        return rv
    }

    /** 第一组：标题 + 4 颗 chip（chip 正好占满一行） */
    private fun oneGroup(): RecyclerView = build(listOf(0, 1, 1, 1, 1), widthPx = 600)

    @Test
    fun `标题跨整行 chip 各占 1 列 同一行的 chip 必须等宽`() {
        val rv = oneGroup()
        val lm = rv.layoutManager as GridLayoutManager
        val widths = (1..4).map { pos ->
            val v = lm.findViewByPosition(pos)!!
            val spanIndex = lm.spanSizeLookup.getSpanIndex(pos, span)
            spanIndex to v.width
        }
        // 4 颗 chip 的跨度都是 1，行内 4 列 → 宽度必须一致
        val distinct = widths.map { it.second }.distinct()
        assertEquals("同一行 4 颗 chip 宽度必须一致，实际=$widths", 1, distinct.size)
    }

    @Test
    fun `相邻两类 chip 之间的横向间隙等于装饰器给的 gap`() {
        val rv = oneGroup()
        val lm = rv.layoutManager as GridLayoutManager
        for (pos in 1..3) {
            val a = lm.findViewByPosition(pos)!!
            val b = lm.findViewByPosition(pos + 1)!!
            assertEquals("pos=$pos 与 pos=${pos + 1} 之间的间隙", gapPx, b.left - a.right)
        }
    }

    @Test
    fun `同一行的 chip 高度必须一致（否则说明有一项被拉伸）`() {
        val rv = oneGroup()
        val lm = rv.layoutManager as GridLayoutManager
        val heights = (1..4).map { lm.findViewByPosition(it)!!.height }.distinct()
        assertEquals("同行 chip 被拉伸成了不同高度，实际=$heights", 1, heights.size)
    }

    @Test
    fun `整行标题也吃满宽度 不与 chip 争同一行`() {
        val rv = oneGroup()
        val lm = rv.layoutManager as GridLayoutManager
        val title = lm.findViewByPosition(0)!!
        assertEquals("标题应跨满整行", rv.width, title.width)
        val firstChip = lm.findViewByPosition(1)!!
        assertTrue("标题换行后 chip 从第二行开始", firstChip.top >= title.bottom)
    }
}