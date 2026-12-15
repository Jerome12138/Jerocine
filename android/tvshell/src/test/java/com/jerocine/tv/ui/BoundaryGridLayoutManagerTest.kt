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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 网格焦点边界（2026-12-14）。
 *
 * 防的是用户报的两个越界：行末按 → 跳到下一行、列底按 ↓ 跳到别的列。
 * 用真实 RecyclerView + 布局后调用 `onInterceptFocusSearch` 断言；
 * 光测 `blocksAt` 不够 —— 真正生效的是拦截方法本身。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BoundaryGridLayoutManagerTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private class Holder(v: View) : RecyclerView.ViewHolder(v)

    private class Adapter(
        private val count: Int,
        /** 这些位置跨整行（模拟标题/筛选行/footer） */
        private val fullSpans: Set<Int> = emptySet(),
    ) : RecyclerView.Adapter<Holder>() {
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

    private fun build(
        columns: Int,
        count: Int,
        fullSpans: Set<Int> = emptySet(),
        blockColumnEnd: Boolean = true,
        blockRowEndDown: Boolean = true,
    ): Pair<RecyclerView, BoundaryGridLayoutManager> {
        val rv = RecyclerView(context)
        val adapter = Adapter(count, fullSpans)
        val lm = BoundaryGridLayoutManager(context, columns, blockColumnEnd, blockRowEndDown)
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
    fun `行末按右键原地不动 不跳到下一行`() {
        val (rv, lm) = build(columns = 3, count = 9)
        // 第 2 个（第 1 行第 3 列）
        val focused = lm.findViewByPosition(2)!!
        assertSame(
            "行末按 → 必须原地停住",
            focused,
            lm.onInterceptFocusSearch(focused, View.FOCUS_RIGHT),
        )
        // 非行末（第 0 个）应交给框架处理
        val first = lm.findViewByPosition(0)!!
        assertTrue(
            "行首按 → 不应被拦",
            lm.onInterceptFocusSearch(first, View.FOCUS_RIGHT) !== first,
        )
    }

    @Test
    fun `行首按左键原地不动`() {
        val (rv, lm) = build(columns = 3, count = 9)
        val focused = lm.findViewByPosition(3)!! // 第 2 行第 1 列
        assertSame(focused, lm.onInterceptFocusSearch(focused, View.FOCUS_LEFT))
    }

    @Test
    fun `最后一行按下键原地不动`() {
        val (rv, lm) = build(columns = 3, count = 9)
        val focused = lm.findViewByPosition(6)!! // 末行第 1 列
        assertSame(
            "末行按 ↓ 不能跳到别的列",
            focused,
            lm.onInterceptFocusSearch(focused, View.FOCUS_DOWN),
        )
    }

    @Test
    fun `首行按下键不被拦 仍能回到上方`() {
        val (rv, lm) = build(columns = 3, count = 9)
        val focused = lm.findViewByPosition(0)!!
        assertTrue(lm.onInterceptFocusSearch(focused, View.FOCUS_UP) !== focused)
    }

    @Test
    fun `跨整行的条目不受列边界限制`() {
        // 位置 0 是整行宽的筛选行：它按 → 应该交给框架（去第 2 行的卡片）
        val (rv, lm) = build(columns = 3, count = 8, fullSpans = setOf(0))
        assertTrue(!lm.blocksAt(0, View.FOCUS_RIGHT))
        assertEquals(0, lm.spanSizeLookup.getSpanIndex(0, 3))
    }

    @Test
    fun `单列列表完全不拦 避免把用户困住`() {
        val (rv, lm) = build(columns = 1, count = 5)
        val focused = lm.findViewByPosition(4)!!
        assertTrue(!lm.blocksAt(4, View.FOCUS_RIGHT))
        assertTrue(!lm.blocksAt(4, View.FOCUS_LEFT))
    }

    @Test
    fun `最后一行不满时 行内末尾按右键原地不动`() {
        // 6 列、只有 10 个：最后一行只有 4 个（跨度 0..3），第 4/5 列没格子。
        // 旧实现只看列号（3 < 5 就放行）→ 焦点跳到别的行；这里必须停住。
        val (rv, lm) = build(columns = 6, count = 10)
        val focused = lm.findViewByPosition(9)!! // 最后一行第 4 个
        assertSame(
            "末行不满时按 → 不能跳到别行",
            focused,
            lm.onInterceptFocusSearch(focused, View.FOCUS_RIGHT),
        )
    }

    // 2026-12-15：两个开关关掉之后应当回到「完全不拦」——
    // 片库左栏的筛选 chip 是嵌在竖向列里的四列小网格，它右侧是结果网格、
    // 下方是下一组，按内容网格的规则拦死会把用户困在单组里（用户报的两条都由此而来）。

    @Test
    fun `关掉列边界后 行末按右键交给框架`() {
        val (_, lm) = build(columns = 4, count = 8, blockColumnEnd = false)
        val focused = lm.findViewByPosition(3)!! // 第 1 行第 4 列（行末）
        assertTrue(
            "关掉列边界后行末 → 不应被拦",
            lm.onInterceptFocusSearch(focused, View.FOCUS_RIGHT) !== focused,
        )
        assertTrue(!lm.blocksAt(3, View.FOCUS_RIGHT))
    }

    @Test
    fun `关掉行末拦截后 最后一行按↓交给框架`() {
        val (_, lm) = build(columns = 4, count = 8, blockRowEndDown = false)
        val focused = lm.findViewByPosition(4)!! // 第 2 行（末行）第 1 列
        assertTrue(
            "关掉行末拦截后末行 ↓ 应交给框架（去下一组）",
            lm.onInterceptFocusSearch(focused, View.FOCUS_DOWN) !== focused,
        )
        assertTrue(!lm.blocksAt(4, View.FOCUS_DOWN))
    }

    @Test
    fun `行内还有格子时 右键放行`() {
        val (rv, lm) = build(columns = 6, count = 10)
        val focused = lm.findViewByPosition(7)!! // 最后一行第 2 个，右侧还有
        assertTrue(lm.onInterceptFocusSearch(focused, View.FOCUS_RIGHT) !== focused)
    }
}
