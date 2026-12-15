package com.jerocine.tv.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.jerocine.tv.ui.view.holdsFocus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 「焦点是否在导航容器里」判定（2026-12-15）。
 *
 * 用户定的返回阶梯第一级：「首页 / 分类页 / 热榜页时，焦点不在导航栏的按钮上 →
 * 先把焦点交回导航栏，这一下返回到此为止」。判定错了不是"多按一下"，
 * 而是**返回键被彻底吞掉**（每次返回都重新交焦点，永远到不了退出闸门）——真机踩过。
 *
 * 三种形态必须都算"在导航里"：
 * 1. 子项持焦（D-pad 停在某个导航项上）；
 * 2. **容器自身持焦**（`RecyclerView.requestFocus()` 之后就是这种，`findFocus()` 返回 null）；
 * 3. 焦点在导航外的内容卡片上 → 不算。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w960dp-h540dp-xhdpi")
class NavFocusOwnershipTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun navList(): RecyclerView {
        val list = RecyclerView(context)
        list.layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
        list.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val tv = TextView(parent.context).apply {
                    isFocusable = true
                    isFocusableInTouchMode = true
                }
                tv.layoutParams = RecyclerView.LayoutParams(120, 60)
                return object : RecyclerView.ViewHolder(tv) {}
            }

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit

            override fun getItemCount(): Int = 2
        }
        val root = FrameLayout(context)
        root.addView(list, ViewGroup.LayoutParams(600, 60))
        root.measure(
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(60, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 600, 60)
        return list
    }

    @Test
    fun `子项持焦算在导航里`() {
        val nav = navList()
        nav.getChildAt(0).requestFocus()
        assertTrue("导航项持焦", holdsFocus(nav))
    }

    @Test
    fun `容器自身持焦也算在导航里 —— findFocus 返回 null 的那个坑`() {
        // 用一个"自身可聚焦、无子项"的容器模拟 RecyclingView.requestFocus() 后的状态：
        // hasFocus()=true 而 findFocus()=null。只判 findFocus 会把这种情况当成"在外面"。
        val container = FrameLayout(context).apply {
            isFocusable = true
            isFocusableInTouchMode = true
        }
        val root = FrameLayout(context)
        root.addView(container, ViewGroup.LayoutParams(600, 60))
        root.measure(
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(60, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 600, 60)
        container.requestFocus()
        assertTrue("容器自身持焦", container.hasFocus())
        assertTrue("判定必须认容器自身持焦", holdsFocus(container))
    }

    @Test
    fun `焦点在导航外的卡片上时不算`() {
        val nav = navList()
        val card = TextView(context).apply { isFocusable = true }
        (nav.parent as ViewGroup).addView(card, ViewGroup.LayoutParams(120, 60))
        card.requestFocus()
        assertFalse("焦点在导航外", holdsFocus(nav))
    }

    @Test
    fun `传 null 直接 false（首页还没建视图时）`() {
        assertFalse(holdsFocus(null))
    }
}
