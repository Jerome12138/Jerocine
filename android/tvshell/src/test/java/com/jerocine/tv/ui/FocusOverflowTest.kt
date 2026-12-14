package com.jerocine.tv.ui

import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.jerocine.tv.R
import com.jerocine.tv.ui.view.FocusOverflow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 放大溢出策略（2026-12-14 第 4 版）。
 *
 * 这一段前后改坏过两次，都是同一个原因：把 `clipChildren` 与 `clipToPadding` 混着用。
 * 这里把正确语义钉住，防止第四次踩坑：
 *
 * - **祖先的 `clipChildren` 必须保持原值**：一旦设 false，列表会画到兄弟节点之上，
 *   演员页的「返回按钮 + 标题」就被盖住（用户实测到过）。
 * - **祖先的 `clipToPadding` 必须放开**：放大的溢出量正好落在页面留白里，
 *   不放开就又被裁（用户也实测到过）。
 * - 列表自身要有竖向留白，让首行向上、末行向下的溢出有地方落。
 */
@RunWith(RobolectricTestRunner::class)
class FocusOverflowTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    /** 三层祖先：root(FrameLayout) → mid(LinearLayout) → list */
    private fun build(): Pair<RecyclerView, List<ViewGroup>> {
        val root = FrameLayout(context)
        val mid = android.widget.LinearLayout(context)
        val list = RecyclerView(context).apply { layoutManager = LinearLayoutManager(context) }
        mid.addView(list)
        root.addView(mid)
        root.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(1920, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 1920, 1080)
        return list to listOf(root, mid)
    }

    @Test
    fun `祖先的 clipChildren 不得被改成 false`() {
        val (list, ancestors) = build()
        FocusOverflow.allowOverflow(list)
        ancestors.forEach {
            assertTrue(
                "祖先 ${it.javaClass.simpleName} 的 clipChildren 必须保持 true，" +
                    "否则列表会盖住返回按钮/标题等兄弟节点",
                it.clipChildren,
            )
        }
    }

    @Test
    fun `祖先的 clipToPadding 必须放开`() {
        val (list, ancestors) = build()
        FocusOverflow.allowOverflow(list)
        ancestors.forEach {
            assertFalse(
                "祖先 ${it.javaClass.simpleName} 的 clipToPadding 必须为 false，" +
                    "否则放大溢出会被裁在 padding 盒边缘",
                it.clipToPadding,
            )
        }
    }

    @Test
    fun `列表自身放开裁切并留出竖向溢出空间`() {
        val (list, _) = build()
        FocusOverflow.allowOverflow(list)
        assertFalse("列表自身 clipChildren 应为 false", list.clipChildren)
        assertFalse("列表自身 clipToPadding 应为 false", list.clipToPadding)
        val pad = context.resources.getDimensionPixelSize(R.dimen.jc_focus_overflow_pad)
        assertTrue("paddingTop 至少应为 ${pad}px，实为 ${list.paddingTop}", list.paddingTop >= pad)
        assertTrue("paddingBottom 至少应为 ${pad}px，实为 ${list.paddingBottom}", list.paddingBottom >= pad)
    }

    @Test
    fun `已有更大留白时不缩小`() {
        val (list, _) = build()
        list.setPadding(0, 100, 0, 120)
        FocusOverflow.allowOverflow(list)
        assertEquals(100, list.paddingTop)
        assertEquals(120, list.paddingBottom)
    }
}