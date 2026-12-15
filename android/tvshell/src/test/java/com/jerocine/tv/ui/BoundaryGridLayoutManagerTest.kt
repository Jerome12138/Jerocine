package com.jerocine.tv.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.jerocine.tv.ui.view.BoundaryGridLayoutManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 网格的「到头就换组」判定（2026-12-15 第三版）。
 *
 * 这一版把上一版的 `blockColumnEnd` / `blockRowEndDown` 两个开关删掉了 ——
 * 规则统一成「本列表内还有同一行/下一行 → 交回框架；到头 → 只在列表外找（见 BoundaryFocus）；
 * 外面也没有 → 停住」。
 *
 * 因此断言分两类：
 * 1. **本列表内还有邻居** → `onInterceptFocusSearch` 返回 null（交回框架，框架移得对）；
 * 2. **本列表内到头** → 返回 `focused`（停住）或 null（反向放行）+ `handsOffAt` 为 true。
 *
 * 为什么不在这里断言"跨到了哪个视图"：跨出去的目标由 [BoundaryFocus] 用真实坐标算，
 * 那部分在 `BoundaryFocusTest` 里用真视图树验；这里只锁"是否该跨"。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BoundaryGridLayoutManagerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private class Adapter(
        private val count: Int,
        private val fullSpans: Set<Int>,
    ) : RecyclerView.Adapter<Adapter.Holder>() {

        class Holder(view: View) : RecyclerView.ViewHolder(view)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(FrameLayout(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    100,
                )
                isFocusable = true
                addView(TextView(context), ViewGroup.LayoutParams.MATCH_PARENT, 100)
            })

        override fun onBindViewHolder(holder: Holder, position: Int) = Unit
        override fun getItemCount(): Int = count
        fun isFullSpan(position: Int) = position in fullSpans
    }

    private fun build(columns: Int, count: Int, fullSpans: Set<Int> = emptySet()):
        Pair<RecyclerView, BoundaryGridLayoutManager> {
        val rv = RecyclerView(context)
        val adapter = Adapter(count, fullSpans)
        val lm = BoundaryGridLayoutManager(context, columns)
        lm.spanSizeLookup = object : androidx.recyclerview.widget.GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int =
                if (adapter.isFullSpan(position)) columns else 1
        }
        rv.layoutManager = lm
        rv.adapter = adapter
        rv.measure(
            View.MeasureSpec.makeMeasureSpec(columns * 100, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
        )
        rv.layout(0, 0, columns * 100, 1000)
        return rv to lm
    }

    @Test
    fun `行末按右键 本列表内已到头 需要交接`() {
        val (_, lm) = build(columns = 3, count = 9)
        assertTrue(lm.handsOffAt(2, View.FOCUS_RIGHT))
        // 孤立列表（外面没有别的容器）→ 停在原地，不能跳到下一行
        val focused = lm.findViewByPosition(2)!!
        assertSame(focused, lm.onInterceptFocusSearch(focused, View.FOCUS_RIGHT))
    }

    @Test
    fun `行内还有格子时 右键交回框架`() {
        val (_, lm) = build(columns = 3, count = 9)
        assertTrue(!lm.handsOffAt(0, View.FOCUS_RIGHT))
        val first = lm.findViewByPosition(0)!!
        assertNull(lm.onInterceptFocusSearch(first, View.FOCUS_RIGHT))
    }

    @Test
    fun `行首按左键 不再硬停 交回框架`() {
        // 上一版这里原地停住；现在交回框架（列表内反走一行是正常行为），
        // 只有当**列表外**真的存在左侧容器时才由 BoundaryFocus 接走。
        val (_, lm) = build(columns = 3, count = 9)
        assertTrue(lm.handsOffAt(3, View.FOCUS_LEFT))
        val focused = lm.findViewByPosition(3)!!
        assertNull(lm.onInterceptFocusSearch(focused, View.FOCUS_LEFT))
    }

    @Test
    fun `最后一行按下键 本列表内到头 需要交接`() {
        val (_, lm) = build(columns = 3, count = 9)
        assertTrue(lm.handsOffAt(6, View.FOCUS_DOWN))
        val focused = lm.findViewByPosition(6)!!
        assertSame(focused, lm.onInterceptFocusSearch(focused, View.FOCUS_DOWN))
    }

    @Test
    fun `首行按上键 交回框架`() {
        val (_, lm) = build(columns = 3, count = 9)
        assertTrue(lm.handsOffAt(0, View.FOCUS_UP))
        val focused = lm.findViewByPosition(0)!!
        assertNull(lm.onInterceptFocusSearch(focused, View.FOCUS_UP))
    }

    @Test
    fun `跨整行的条目不受列边界限制`() {
        val (_, lm) = build(columns = 3, count = 8, fullSpans = setOf(0))
        assertTrue(!lm.handsOffAt(0, View.FOCUS_RIGHT))
        assertEquals(0, lm.spanSizeLookup.getSpanIndex(0, 3))
    }

    @Test
    fun `最后一行不满时 行内末尾按右键 需要交接`() {
        // 6 列、只有 10 个：最后一行只有 4 个（跨度 0..3），第 4/5 列没格子。
        // 旧实现只看列号（3 < 5 就放行）→ 焦点跳到别的行；这里必须判为"到头"。
        val (_, lm) = build(columns = 6, count = 10)
        assertTrue(lm.handsOffAt(9, View.FOCUS_RIGHT))
        val focused = lm.findViewByPosition(9)!!
        assertSame(focused, lm.onInterceptFocusSearch(focused, View.FOCUS_RIGHT))
    }

    @Test
    fun `行内还有格子时 右键不需要交接`() {
        val (_, lm) = build(columns = 6, count = 10)
        assertTrue(!lm.handsOffAt(7, View.FOCUS_RIGHT)) // 最后一行第 2 个，右侧还有
    }

    @Test
    fun `单列网格的任何左右键都算到头 需要交接`() {
        // spanCount = 1 时每一行只有 1 个，左右都没有同行邻居 ⇒ 一律跨容器交接。
        // 这是片库左栏那种"单列但用网格实现"的场景，按 → 必须能去右栏。
        val (_, lm) = build(columns = 1, count = 5)
        assertTrue(lm.handsOffAt(0, View.FOCUS_RIGHT))
        assertTrue(lm.handsOffAt(0, View.FOCUS_LEFT))
    }
}