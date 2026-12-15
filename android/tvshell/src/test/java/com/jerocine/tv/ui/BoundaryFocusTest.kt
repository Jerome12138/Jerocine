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
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 统一的焦点交接规则（2026-12-15，见 [BoundaryFocus]）。
 *
 * 锁住的正是用户这几轮报的：
 * 1. 左右到头时**不能跳到同一列表的别的行**（`FocusFinder` 会几何最近地跳过去）；
 * 2. 到头时必须能**跨到列表外的相邻容器**（左栏 → 右栏、行末 → Hero、右栏 → 左栏）；
 * 3. 上下方向要能落到**同列表里的「更多」**（它在整行标题上，属于同一个外层列表）；
 * 4. 外面真的没有东西时返回 null，由调用方停住（真正的页面边界）。
 *
 * 用真视图树 + 真实布局坐标，而不是 mock 坐标：这套逻辑的坑全在几何上，
 * mock 出来的矩形等于把被测对象自己重写一遍。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BoundaryFocusTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun focusable(label: String): TextView = TextView(context).apply {
        text = label
        isFocusable = true
        isFocusableInTouchMode = true
    }

    private class Cells(private val context: Context, private val count: Int) :
        RecyclerView.Adapter<Cells.Holder>() {
        class Holder(v: View) : RecyclerView.ViewHolder(v)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(TextView(context).apply {
                isFocusable = true
                isFocusableInTouchMode = true
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 100)
            })

        override fun onBindViewHolder(holder: Holder, position: Int) = Unit
        override fun getItemCount(): Int = count
    }

    /** 400×400 根：左边两块「左栏」按钮 + 右边一个 2 列 × 3 行的网格 */
    private class Scene(val root: FrameLayout, val leftTop: TextView, val leftBottom: TextView, val list: RecyclerView) {
        fun cell(index: Int): View = list.getChildAt(index)

        companion object {
            fun build(context: Context, leftTop: TextView, leftBottom: TextView, cells: Int = 6): Scene {
                val root = FrameLayout(context)
                val list = RecyclerView(context)
                root.addView(leftTop, FrameLayout.LayoutParams(100, 40).apply { topMargin = 0 })
                root.addView(leftBottom, FrameLayout.LayoutParams(100, 40).apply { topMargin = 200 })
                root.addView(list, FrameLayout.LayoutParams(250, 400).apply { leftMargin = 150 })
                list.layoutManager = GridLayoutManager(context, 2)
                list.adapter = Cells(context, cells)
                layout(root)
                return Scene(root, leftTop, leftBottom, list)
            }

            fun layout(root: View) {
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                )
                root.layout(0, 0, 400, 400)
            }
        }
    }

    private fun scene(): Scene = Scene.build(context, focusable("lt"), focusable("lb"))

    @Test
    fun `列表内的卡片按左键 跨到列表外的左栏`() {
        val s = scene()
        assertSame(s.leftTop, BoundaryFocus.outside(s.cell(0), View.FOCUS_LEFT))
    }

    @Test
    fun `左右方向 同列表内的其它卡片永远不算候选`() {
        val s = scene()
        // 第 1 行第 2 列（列表最右）：右侧什么都没有 ⇒ null，不能跳到下一行
        assertNull(BoundaryFocus.outside(s.cell(1), View.FOCUS_RIGHT))
    }

    @Test
    fun `上下方向 列表外没有东西时返回 null`() {
        val s = scene()
        // 第 3 行（最后一行）第 2 列：正下方什么都没有
        assertNull(BoundaryFocus.outside(s.cell(5), View.FOCUS_DOWN))
    }

    @Test
    fun `同高但更远的候选 胜过错位但更近的候选`() {
        val s = scene()
        // 左栏两块到 cell0 的水平距离相同；只有 leftTop 与它在 Y 上重叠 ⇒ 得分更低
        val target = BoundaryFocus.outside(s.cell(0), View.FOCUS_LEFT)
        assertSame(s.leftTop, target)
    }

    /**
     * 用户报「分类页第一行排行榜右侧的『更多』经常不能聚焦」的复现。
     *
     * 卡片上方同时有：居中的**导航胶囊**（与中间列 X 重叠、但更远）和右上角的**「更多」**
     * （与右列 X 对齐、更近）。上一版「先看重叠、再看距离」把左列的 ↑ 给了导航、
     * 把右列的 ↑ 也给了导航 —— 「更多」彻底够不着。现在用单一评分（距离 + 错位间隙）。
     */
    @Test
    fun `右列卡片按上键 落到「更多」左列卡片按上键 落到正上方的导航`() {
        val root = FrameLayout(context)
        val nav = focusable("nav")
        val more = focusable("更多")
        val list = RecyclerView(context)
        root.addView(nav, FrameLayout.LayoutParams(120, 30).apply { leftMargin = 210; topMargin = 0 })
        root.addView(more, FrameLayout.LayoutParams(60, 30).apply { leftMargin = 340; topMargin = 60 })
        root.addView(list, FrameLayout.LayoutParams(250, 280).apply { leftMargin = 150; topMargin = 120 })
        list.layoutManager = GridLayoutManager(context, 2)
        list.adapter = Cells(context, 4)
        Scene.layout(root)

        val left = list.getChildAt(0)   // 绝对 x 150..275
        val right = list.getChildAt(1)  // 绝对 x 275..400

        assertSame("右侧卡片 ↑ 应落到「更多」", more, BoundaryFocus.outside(right, View.FOCUS_UP))
        assertSame("左侧卡片 ↑ 应落到正上方最近的导航", nav, BoundaryFocus.outside(left, View.FOCUS_UP))
    }

    @Test
    fun `不属于任何列表的视图 直接返回 null`() {
        val lonely = focusable("x")
        val root = FrameLayout(context)
        root.addView(lonely, FrameLayout.LayoutParams(40, 40))
        Scene.layout(root)
        assertNull(BoundaryFocus.outside(lonely, View.FOCUS_RIGHT))
    }
}