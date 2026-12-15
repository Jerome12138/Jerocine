package com.jerocine.tv.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.jerocine.tv.ui.view.BoundaryHorizontalLayoutManager
import com.jerocine.tv.ui.view.BoundaryLinearLayoutManager
import com.jerocine.tv.ui.view.FirstFocusableTarget
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 焦点两处修复（2026-12-14）。
 *
 * 1. `FirstFocusableTarget`：首页冷启动要按**视觉顺序**取第一个可聚焦元素
 *    （左上第一张历史卡），而不是写死 hero —— 用户报「冷启动聚焦在页面中间/电影片上」。
 * 2. 横向 `BoundaryLinearLayoutManager`：横向影片行末尾按 → 不能跳到别的行
 *    （用户报「向右还是会跳到别的行」；首页那几行是横向列表，网格管理器管不到）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class FocusBoundsTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    // ---------------- FirstFocusableTarget ----------------

    private fun focusable(text: String) = TextView(context).apply {
        this.text = text
        isFocusable = true
    }

    private fun ignored(text: String) = TextView(context).apply {
        this.text = text
        isFocusable = false
    }

    @Test
    fun `按视觉顺序取第一个可聚焦元素`() {
        val row = FrameLayout(context)
        row.addView(ignored("图标"))
        row.addView(focusable("第一张卡"))
        row.addView(focusable("第二张卡"))
        assertSame("应取第一个可聚焦的那个", row.getChildAt(1), FirstFocusableTarget.find(row))
    }

    @Test
    fun `不可见分支整枝跳过`() {
        val root = FrameLayout(context)
        val hidden = FrameLayout(context).apply { visibility = View.GONE }
        hidden.addView(focusable("藏起来的"))
        root.addView(hidden)
        root.addView(focusable("可见的"))
        assertSame("不可见分支里的元素不能被选中", root.getChildAt(1), FirstFocusableTarget.find(root))
    }

    @Test
    fun `容器自身可聚焦时 子级优先`() {
        val hero = FrameLayout(context).apply { isFocusable = true }
        hero.addView(ignored("封面图"))
        assertSame("子级都不可聚焦时回到容器自身（hero 就是这样）", hero, FirstFocusableTarget.find(hero))
    }

    @Test
    fun `空 RecyclerView 不返回容器自身`() {
        val rv = RecyclerView(context)
        // 没有 item 时返回 null：否则焦点会给到容器，用户看着「哪都没选中」
        assertNull(FirstFocusableTarget.find(rv))
    }

    @Test
    fun `RecyclerView 取第一个可见子项`() {
        val rv = RecyclerView(context)
        rv.layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                object : RecyclerView.ViewHolder(focusable("卡")) {}
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
            override fun getItemCount() = 3
        }
        rv.measure(
            View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
        )
        rv.layout(0, 0, 1200, 400)
        val first = FirstFocusableTarget.find(rv)
        assertTrue("应拿到第 0 个子项（不能是容器自身）", first != null && first !== rv)
    }

    // ---------------- 横向边界 ----------------

    private fun horizontalList(count: Int, widthPx: Int = 300): Pair<RecyclerView, BoundaryHorizontalLayoutManager> {
        val lm = BoundaryHorizontalLayoutManager(context)
        val rv = RecyclerView(context)
        rv.layoutManager = lm
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val v = FrameLayout(context)
                v.addView(focusable("卡"))
                v.layoutParams = RecyclerView.LayoutParams(widthPx, 200)
                return object : RecyclerView.ViewHolder(v) {}
            }
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
            override fun getItemCount() = count
        }
        rv.measure(
            View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
        )
        rv.layout(0, 0, 1200, 200)
        return rv to lm
    }

    @Test
    fun `横向行末按右键原地不动`() {
        val (rv, _) = horizontalList(count = 3)
        val last = rv.findViewHolderForAdapterPosition(2)!!.itemView
        val focusedChild = (last as ViewGroup).getChildAt(0)
        assertSame(
            "行末 → 不能跳到下一行",
            focusedChild,
            rv.layoutManager!!.onInterceptFocusSearch(focusedChild, View.FOCUS_RIGHT),
        )
    }

    @Test
    fun `横向行内按右键放行`() {
        val (rv, _) = horizontalList(count = 3)
        val first = rv.findViewHolderForAdapterPosition(0)!!.itemView
        val focusedChild = (first as ViewGroup).getChildAt(0)
        val result = rv.layoutManager!!.onInterceptFocusSearch(focusedChild, View.FOCUS_RIGHT)
        assertFalse("行内还有卡时 → 必须放行", result === focusedChild)
    }

    @Test
    fun `横向行首按左键交回框架 不再硬停`() {
        // 2026-12-15 统一规则：反向到头的处理是「列表外有东西就交出去，没有就交回框架」——
        // 不再原地停住（上一版硬停会让首页近期历史第 1 张卡按 ← 卡死）。
        val (rv, _) = horizontalList(count = 3)
        val first = rv.findViewHolderForAdapterPosition(0)!!.itemView
        val focusedChild = (first as ViewGroup).getChildAt(0)
        assertNull(
            "行首 ← 且列表外无目标时交回框架",
            rv.layoutManager!!.onInterceptFocusSearch(focusedChild, View.FOCUS_LEFT),
        )
    }
}