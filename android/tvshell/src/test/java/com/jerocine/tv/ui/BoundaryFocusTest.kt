package com.jerocine.tv.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.jerocine.tv.ui.view.BoundaryFocus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 统一的焦点交接规则（2026-12-15，见 [BoundaryFocus]）。
 *
 * 锁住的正是用户这一轮报的三条：
 * 1. **不能跳到同一列表的别的行/列**（左右到头时系统会几何最近地跳过去）；
 * 2. **必须能跨到列表外的相邻容器**（左栏 → 右栏、行末 → Hero、右栏 → 左栏）；
 * 3. 列表外也没有东西时返回 null，由调用方停住（真正的页面边界）。
 *
 * 用真视图树 + 真实布局坐标，而不是 mock 坐标：这套逻辑的坑全在几何上，
 * mock 出来的矩形等于把被测对象自己重写一遍。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BoundaryFocusTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** 一个 400×400 的根：左边两块「左栏」按钮，右边一个 2 列 × 3 行的网格列表 */
    private class Scene(context: Context) {
        val root = FrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(400, 400)
        }
        val leftTop = focusable(context, "lt")
        val leftBottom = focusable(context, "lb")
        val list = RecyclerView(context)

        init {
            root.addView(leftTop, FrameLayout.LayoutParams(100, 40).apply {
                leftMargin = 0
                topMargin = 0
            })
            root.addView(leftBottom, FrameLayout.LayoutParams(100, 40).apply {
                leftMargin = 0
                topMargin = 200
            })
            root.addView(list, FrameLayout.LayoutParams(250, 400).apply {
                leftMargin = 150
                topMargin = 0
            })
            list.layoutManager = GridLayoutManager(context, 2)
            list.adapter = Cells(context, 6)
            root.measure(
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            )
            root.layout(0, 0, 400, 400)
        }

        fun cell(index: Int): View = list.getChildAt(index)
    }

    private class Cells(private val context: Context, private val count: Int) :
        RecyclerView.Adapter<Cells.Holder>() {
        class Holder(v: View) : RecyclerView.ViewHolder(v)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(focusable(context, "cell").apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 100,
                )
            })

        override fun onBindViewHolder(holder: Holder, position: Int) = Unit
        override fun getItemCount(): Int = count
    }

    @Test
    fun `列表内的卡片按左键 跨到列表外的左栏`() {
        val s = Scene(context)
        val c0 = s.cell(0)
        // 同一列表里没有"左侧同行"的卡片，但别处有左栏 —— 交接应落到左栏
        assertSame(s.leftTop, BoundaryFocus.outside(c0, View.FOCUS_LEFT))
    }

    @Test
    fun `同列表内的其它卡片永远不算候选`() {
        val s = Scene(context)
        val c1 = s.cell(1) // 第 1 行第 2 列（列表最右）
        // 右侧什么都没有；列表内也没有更右的格子 —— 不能跳到下一行，必须返回 null
        assertNull(BoundaryFocus.outside(c1, View.FOCUS_RIGHT))

        val c3 = s.cell(3) // 第 2 行第 2 列（最右）
        // 正下方是列表内自己的下一行 —— 必须排除；剩下的只有左栏那块（正交不重叠，
        // 走"纯距离"兜底），但无论如何**不能是同列表的卡片**。
        val down = BoundaryFocus.outside(c3, View.FOCUS_DOWN)
        assertTrue(
            "同列表内的下行邻居不能当成交接目标，实际拿到 $down",
            down == null || (down !== s.cell(4) && down !== s.cell(5)),
        )
    }

    @Test
    fun `正交有重叠的候选优先于更近但错位的候选`() {
        val s = Scene(context)
        val c0 = s.cell(0)
        // 左栏两块到 c0 的水平距离相同；只有 leftTop 与它在 Y 上有重叠
        val target = BoundaryFocus.outside(c0, View.FOCUS_LEFT)
        assertSame(s.leftTop, target)
        assertTrue(
            "leftBottom 与 c0 在纵向完全不重叠，不该被选中",
            target !== s.leftBottom,
        )
    }

    @Test
    fun `两个方向都没东西时返回 null 让调用方停住`() {
        val s = Scene(context)
        val c3 = s.cell(3)
        assertNull(BoundaryFocus.outside(c3, View.FOCUS_RIGHT))
        // 右上方那块是"列表外"但方向不符（在上方），按 → 不该被选中
        assertNull(BoundaryFocus.outside(s.cell(1), View.FOCUS_RIGHT))
    }

    @Test
    fun `不属于任何列表的视图 直接返回 null`() {
        val lonely = focusable(context, "x")
        val root = FrameLayout(context)
        root.addView(lonely, FrameLayout.LayoutParams(40, 40))
        root.measure(
            View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 100, 100)
        assertNull(BoundaryFocus.outside(lonely, View.FOCUS_RIGHT))
    }

    companion object {
        private fun focusable(context: Context, label: String): TextView =
            TextView(context).apply {
                text = label
                isFocusable = true
                isFocusableInTouchMode = true
            }
    }
}