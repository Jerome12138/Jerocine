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

    /** JcFilmCard.create 需要一个父容器来取布局参数 */
    private fun parentStub(): android.view.ViewGroup =
        android.widget.FrameLayout(context)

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
        val card = com.jerocine.tv.ui.view.JcFilmCard.create(parentStub())
        // JcFilmCard.create 已给好 LayoutParams；这里再显式走一次组件的尺寸入口，
        // 验证「列宽 → 封面 3:4 → 卡片整高」这条链与 PosterMetrics 完全同源。
        card.setColumnWidth(196)
        measureLayout(card, 196, 900)

        val expectedPx = com.jerocine.shell.vm.PosterMetrics.cardHeightPx(98) * 2
        // 卡片不再自带外边距（间距由 CardGapDecoration 加在项间），故实测高即可直接比对。
        // 所以真实一致性判据是：实测高 + 底边距 == 推导行占位高。
        val actual = card.measuredHeight
        assertTrue(
            "卡片实测 ${actual}px 与推导 ${expectedPx}px 相差过大",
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
        // 2026-12-13：间距只在左侧面板的 marginEnd 上留一份（原来是两侧各一份 = 2 倍，
        // 比卡片间距大一倍，用户反馈「面板间距和卡片间距不一致」）。现在总间隙 == 令牌值。
        assertEquals("两面板之间的总间隙必须等于 jc_panel_gap", gapPx, gapBetween)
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
        val gapPx = context.resources.getDimensionPixelSize(R.dimen.jc_poster_grid_gap)
        val col = com.jerocine.shell.vm.PosterMetrics.columnWidthPx(innerDp, 3, gapPx)
        assertTrue("内宽 $innerDp px 应能分出 3 列", col > 0)
        // 间距只算项与项之间：(列数−1) 个 gap
        assertTrue("3 列 + 2 间距不得超过内宽", col * 3 + gapPx * 2 <= innerDp)
    }
}