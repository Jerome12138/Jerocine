package com.jerocine.tv.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.jerocine.tv.ui.view.ListFocusAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 「从焦点 View 反查列表项位置」的回归用例（2026-12-14）。
 *
 * 挡的是**首页一进去就闪退**的那个崩溃：
 * 原实现直接 `layoutManager.getPosition(focusView)`，当焦点落在列表项内部的 View
 * （hero 的 ImageView、金刚区卡片等，它们都带 `tag = mid`）时，
 * `LinearLayout.LayoutParams` 会被强转成 `RecyclerView.LayoutParams` → ClassCastException。
 *
 * 这里用真实 RecyclerView 布局：item 根是 LinearLayout，内部再套一个 tag=Long 的 TextView，
 * 对**内部**那个 View 调用定位 —— 旧实现必抛异常，新实现返回项位置。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ListFocusAnchorTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private class Holder(v: View) : RecyclerView.ViewHolder(v)

    /** 每个 item 内部都放一个 tag=mid 的子 View，模拟 hero / 金刚区卡片的真实结构 */
    private class Adapter(private val mids: List<Long>) : RecyclerView.Adapter<Holder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val root = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    100,
                )
            }
            val inner = TextView(parent.context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    100,
                )
            }
            root.addView(inner)
            return Holder(root)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            // tag 放在**内部子 View**上：正是崩溃路径（焦点在项内，不是项本身）
            (holder.itemView as ViewGroup).getChildAt(0).tag = mids[position]
        }

        override fun getItemCount(): Int = mids.size
    }

    private fun layoutList(count: Int = 6): Pair<RecyclerView, Adapter> {
        val rv = RecyclerView(context)
        val adapter = Adapter((0 until count).map { (it + 1).toLong() })
        rv.layoutManager = LinearLayoutManager(context)
        rv.adapter = adapter
        rv.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY),
        )
        rv.layout(0, 0, 1080, 2000)
        return rv to adapter
    }

    @Test
    fun `焦点在列表项内部时不抛异常 且能定位到所属项`() {
        val (rv, _) = layoutList()
        val first = rv.findViewHolderForAdapterPosition(0)!!
        val inner = (first.itemView as ViewGroup).getChildAt(0)

        // 旧实现这里会抛 ClassCastException（LinearLayout.LayoutParams → RecyclerView.LayoutParams）
        val located = ListFocusAnchor.locate(rv, inner)
        assertNotNull("焦点在项内部时必须能定位（旧实现会崩）", located)
        assertEquals("内部 View 应定位到所属项的位置 0", 0, located!!.first)
    }

    @Test
    fun `焦点在项本身也照常定位`() {
        val (rv, _) = layoutList()
        val second = rv.findViewHolderForAdapterPosition(1)!!
        val located = ListFocusAnchor.locate(rv, second.itemView)
        assertEquals(1, located?.first)
    }

    @Test
    fun `焦点与列表无关时返回 null 而不是崩溃`() {
        val (rv, _) = layoutList()
        val outsider = FrameLayout(context)
        assertNull("不在列表里的 View 必须返回 null", ListFocusAnchor.locate(rv, outsider))
    }

    @Test
    fun `焦点为 null 时返回 null`() {
        val (rv, _) = layoutList()
        assertNull(ListFocusAnchor.locate(rv, null))
    }

    @Test
    fun `偏移取自列表项而不是内部 View`() {
        val (rv, _) = layoutList()
        val holder = rv.findViewHolderForAdapterPosition(1)!!
        val inner = (holder.itemView as ViewGroup).getChildAt(0)
        val located = ListFocusAnchor.locate(rv, inner)
        assertNotNull(located)
        // 偏移 = 项顶边 - 列表 paddingTop；这里 padding 为 0，第 2 项顶边 = 100px
        assertTrue("偏移应取自列表项顶边（约 100px），实际=${located!!.second}", located.second in 90..110)
    }
}