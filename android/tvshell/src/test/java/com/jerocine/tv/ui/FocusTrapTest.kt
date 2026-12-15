package com.jerocine.tv.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.jerocine.player.ui.FocusTrap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 覆盖层的焦点陷阱（2026-12-15，见 [FocusTrap]）。
 *
 * 用户报「抽屉出现时焦点会切到外面」：设置抽屉是挂在 `android.R.id.content` 上的普通视图，
 * 不是 Dialog 窗口，下面那层内容区照样可聚焦。这里锁住三件事：
 * 1. 打开后，除覆盖层外的**直接子级**整棵子树不可焦；
 * 2. 关闭后**按原值**还原（不能把各页自己的 focusable 配置改花）；
 * 3. 幂等：重复 block 不重复记录；未 block 就 release 是空操作。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FocusTrapTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun button(label: String): TextView = TextView(context).apply {
        text = label
        isFocusable = true
    }

    @Test
    fun `打开后内容区整棵子树不可焦 关闭后按原值还原`() {
        val root = FrameLayout(context)
        val page = FrameLayout(context)
        val pageButton = button("页内按钮")
        page.addView(pageButton, FrameLayout.LayoutParams(40, 40))
        val overlay = FrameLayout(context)
        val overlayButton = button("抽屉按钮")
        overlay.addView(overlayButton, FrameLayout.LayoutParams(40, 40))
        root.addView(page, FrameLayout.LayoutParams(200, 200))
        root.addView(overlay, FrameLayout.LayoutParams(200, 200))

        val before = page.descendantFocusability
        val trap = FocusTrap()
        trap.block(root, overlay)

        assertTrue("已进入拦截态", trap.isBlocking())
        assertEquals(
            "内容区整棵子树必须不可焦",
            ViewGroup.FOCUS_BLOCK_DESCENDANTS,
            page.descendantFocusability,
        )
        // 覆盖层自己不受影响
        assertEquals(before, overlay.descendantFocusability)
        assertTrue(overlayButton.isFocusable)

        trap.release()
        assertFalse("已退出拦截态", trap.isBlocking())
        assertEquals("必须还原成原值，而不是某个固定值", before, page.descendantFocusability)
    }

    @Test
    fun `不可焦的子级不被记录 也不受影响`() {
        val root = FrameLayout(context)
        val gone = FrameLayout(context).apply { visibility = View.GONE }
        val overlay = FrameLayout(context)
        root.addView(gone, FrameLayout.LayoutParams(100, 100))
        root.addView(overlay, FrameLayout.LayoutParams(100, 100))

        val trap = FocusTrap()
        trap.block(root, overlay)
        // GONE 的子级本来就够不着，不该被改标记
        assertEquals(ViewGroup.FOCUS_BEFORE_DESCENDANTS, gone.descendantFocusability)
        trap.release()
    }

    @Test
    fun `重复 block 幂等 不覆盖已记录的原值`() {
        val root = FrameLayout(context)
        val page = FrameLayout(context)
        val overlay = FrameLayout(context)
        root.addView(page, FrameLayout.LayoutParams(100, 100))
        root.addView(overlay, FrameLayout.LayoutParams(100, 100))

        val trap = FocusTrap()
        trap.block(root, overlay)
        trap.block(root, overlay) // 第二次不应把 BLOCK_DESCENDANTS 记成"原值"
        trap.release()
        assertEquals(ViewGroup.FOCUS_BEFORE_DESCENDANTS, page.descendantFocusability)
    }

    @Test
    fun `未 block 就 release 是空操作`() {
        val trap = FocusTrap()
        trap.release()
        assertFalse(trap.isBlocking())
    }
}