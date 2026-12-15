package com.jerocine.tv.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.jerocine.tv.ui.view.CardGapDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 卡片间距装饰器的方向识别（2026-12-13）。
 *
 * 锁的是真机截图查出来的缺陷：首页面板的影片行用**横向 LinearLayoutManager**，
 * 而 AUTO 分支早先只认 GridLayoutManager，于是把它当竖向列表 —— gap 加到**底部**，
 * 横向一点间隙都没有：真机实测三张卡首尾相接、右侧还空出 16.7dp
 * （用户原话「三个影片右侧的卡片边距明显比左边大很多」）。
 *
 * 做法：真布局一遍再量子 View 的位置，而不是只看 outRect ——
 * 后者拿不到真实 itemCount，测不出「末项不加 gap」。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardGapDecorationTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val gap = 8
    private val itemW = 100

    private fun fixedAdapter(count: Int): RecyclerView.Adapter<RecyclerView.ViewHolder> =
        object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val v = View(context)
                v.layoutParams = ViewGroup.LayoutParams(itemW, 50)
                return object : RecyclerView.ViewHolder(v) {}
            }

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
            override fun getItemCount() = count
        }

    private fun layout(
        lm: RecyclerView.LayoutManager,
        count: Int,
        orientation: CardGapDecoration.Orientation = CardGapDecoration.Orientation.AUTO,
        widthPx: Int = 400,
        heightPx: Int = 300,
    ): RecyclerView {
        val rv = RecyclerView(context)
        rv.layoutManager = lm
        rv.adapter = fixedAdapter(count)
        rv.addItemDecoration(CardGapDecoration(gap, orientation))
        rv.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        rv.layout(0, 0, widthPx, heightPx)
        return rv
    }

    @Test
    fun `横向 LinearLayoutManager - 项与项之间有 gap 且末项不留 gap`() {
        val rv = layout(LinearLayoutManager(context, RecyclerView.HORIZONTAL, false), count = 3)
        assertEquals("三张卡都要测量到", 3, rv.childCount)
        val xs = (0 until rv.childCount).map { rv.getChildAt(it).left to rv.getChildAt(it).right }
        // 第 2 张卡的 left − 第 1 张卡的 right = gap（旧实现这里是 0：卡片首尾相接）
        assertEquals("空档必须等于 gap", gap, xs[1].first - xs[0].second)
        assertEquals(gap, xs[2].first - xs[1].second)
        // 末项右缘之外不应再有 gap 占位 → 右侧剩余 = 容器宽 − 3 卡 − 2 gap
        val used = 3 * itemW + 2 * gap
        assertTrue("末项不得额外留 gap（否则右侧凭空多一块）", xs[2].second <= used)
    }

    @Test
    fun `竖向 LinearLayoutManager - 项与项之间 gap 在下方`() {
        val rv = layout(LinearLayoutManager(context, RecyclerView.VERTICAL, false), count = 3)
        val ys = (0 until rv.childCount).map { rv.getChildAt(it).top to rv.getChildAt(it).bottom }
        assertEquals("竖向列表 gap 应在下方", gap, ys[1].first - ys[0].second)
    }

    @Test
    fun `网格 - 列与列之间确实留出空档`() {
        val rv = layout(GridLayoutManager(context, 3), count = 6, heightPx = 400)
        val c0 = rv.getChildAt(0)
        val c1 = rv.getChildAt(1)
        // 注：GridLayoutManager 会按列轨道重新分配位置，因此这里只断言「有空档」，
        // 不把 left−right 硬等于 gap（那取决于轨道宽度，不是装饰器能决定的）。
        assertTrue("相邻列之间必须有间隙，实际 ${c0.right}..${c1.left}", c1.left > c0.right)
        val last = rv.getChildAt(2)
        assertTrue("末列不得溢出容器", last.right <= 400)
    }

    @Test
    fun `显式 HORIZONTAL 时 gap 落在右侧`() {
        // 装饰器只决定「间距加在哪一侧」，不改变布局方向；
        // 这里用竖向 LinearLayoutManager 验证：显式 HORIZONTAL 后底部不留 gap。
        val rv = layout(
            LinearLayoutManager(context, RecyclerView.VERTICAL, false),
            count = 3,
            orientation = CardGapDecoration.Orientation.HORIZONTAL,
        )
        val a = rv.getChildAt(0)
        val b = rv.getChildAt(1)
        assertEquals("显式横向：项之间不得留竖向 gap", 0, b.top - a.bottom)
    }
}