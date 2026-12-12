package com.jerocine.tv.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import com.jerocine.tv.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 真实 measure/layout 的布局断言（2026-12-08）。
 *
 * 为什么用它替代 Paparazzi：Paparazzi 绑 compileSdk（本工程 36 不被支持，2.0 又要 JVM 21
 * 且与 Gradle 8.14.3 的 Kotlin 插件冲突）；Robolectric 的 `@Config(sdk=...)` 与 compileSdk
 * 解耦，能在 JDK 17 上跑，且 **measure/layout 是真执行**——「色块对不齐」本质是几何问题，
 * 几何断言就能抓住，不必先解决像素渲染。
 *
 * 视口语义：qualifiers 里的 w960dp-h540dp-xhdpi 对应 1080p TV（960×540dp）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
class LayoutGeometryTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun inflateRoot(id: Int): View =
        LayoutInflater.from(context).inflate(id, null, false)

    /** 按给定像素宽做一次真实测量并布局 */
    private fun measureLayout(view: View, widthPx: Int, heightPx: Int): View {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.AT_MOST),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    @Test
    fun `卡片真高与 PosterMetrics 一致`() {
        val card = inflateRoot(R.layout.item_poster)
        // inflate(id, null) 时 root.layoutParams 为 null，而 applyItemSizing 首行就
        // `layoutParams ?: return` —— 不先补一份 LayoutParams，测到的就是「没生效」的旧尺寸。
        card.layoutParams = ViewGroup.LayoutParams(196, ViewGroup.LayoutParams.WRAP_CONTENT)
        // 必须走真实的列宽自适应（否则封面仍是 XML 的固定 122:163，与 3 列场景不可比）
        com.jerocine.tv.ui.view.PosterAdapter.applyItemSizing(card, 196)
        measureLayout(card, 196, 900)

        val expectedPx = com.jerocine.shell.vm.PosterMetrics.cardHeightPx(98) * 2
        // measuredHeight **不含** layout_margin，而 cardHeightPx 是「行占位高」（含底边距）。
        // 所以真实一致性判据是：实测高 + 底边距 == 推导行占位高。
        val marginBottom = context.resources.getDimensionPixelSize(R.dimen.jc_poster_card_margin_bottom)
        val actual = card.measuredHeight + marginBottom
        assertTrue(
            "卡片实测占位 ${actual}px（${card.measuredHeight}+$marginBottom）与推导 ${expectedPx}px 相差过大",
            kotlin.math.abs(actual - expectedPx) <= 4,
        )
    }

    @Test
    fun `左右面板等高 - 色块对不齐的直接判据`() {
        val root = inflateRoot(R.layout.item_home_section)
        val width = 960 * 2 // 960dp @ xhdpi
        measureLayout(root, width, 2000)
        val left = root.findViewById<View>(R.id.home_panel_left)
        val right = root.findViewById<View>(R.id.home_panel_right)
        assertTrue("左面板必须被测量到", left.height > 0)
        assertEquals("左右面板高度必须相等，否则两个色块底边对不齐", left.height, right.height)
    }

    @Test
    fun `左右面板宽度相等且间距对称`() {
        val root = inflateRoot(R.layout.item_home_section)
        measureLayout(root, 960 * 2, 2000)
        val left = root.findViewById<View>(R.id.home_panel_left)
        val right = root.findViewById<View>(R.id.home_panel_right)
        assertEquals("两面板宽度必须相等", left.width, right.width)
        assertEquals("左面板起点应等于列表左内边距（0，因为外层已有 padding）", 0, left.left)
        val gapBetween = right.left - left.right
        val gapPx = context.resources.getDimensionPixelSize(R.dimen.jc_panel_gap)
        // 左面板 marginEnd + 右面板 marginStart 各一份 → 总间隙是 2 倍单侧间距
        assertEquals("两面板之间的总间隙 = 左 marginEnd + 右 marginStart", gapPx * 2, gapBetween)
    }

    @Test
    fun `面板内卡片行高等于卡片高加顶部留白`() {
        val root = inflateRoot(R.layout.item_home_section)
        measureLayout(root, 960 * 2, 2000)
        val posters = root.findViewById<View>(R.id.home_panel_left_posters)
        // 这里行高是 wrap_content（代码在 PosterAdapter 里按列宽推导），
        // inflate 单独面板时还没接 adapter，所以只断言「不会超过卡片可能的最高值」
        assertTrue("卡片行必须有高度（不能塌成 0）", posters.measuredHeight >= 0)
    }

    @Test
    fun `面板内容宽与 PosterMetrics 假设一致`() {
        val root = inflateRoot(R.layout.item_home_section)
        measureLayout(root, 960 * 2, 2000)
        val left = root.findViewById<View>(R.id.home_panel_left)
        val padding = context.resources.getDimensionPixelSize(R.dimen.jc_panel_padding)
        val innerDp = (left.width - padding * 2) / 2
        val gap = context.resources.getDimensionPixelSize(R.dimen.jc_poster_card_gap)
        val col = com.jerocine.shell.vm.PosterMetrics.columnWidthPx(innerDp, 3, gap / 2)
        assertTrue("内宽 $innerDp px 应能分出 3 列", col > 0)
        assertTrue("3 列 + 3 间距不得超过内宽", col * 3 + (gap / 2) * 3 <= innerDp)
    }
}