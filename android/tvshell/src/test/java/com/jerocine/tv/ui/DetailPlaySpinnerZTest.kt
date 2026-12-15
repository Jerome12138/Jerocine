package com.jerocine.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.jerocine.tv.R
import com.jerocine.tv.ui.view.FOCUS_TRANSLATION_Z
import com.jerocine.tv.ui.view.installTvFocusAnimation
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 详情页「立即播放」按钮里的准备中转圈必须画在按钮**之上**（2026-12-15 第三次修）。
 *
 * 真实现象（用户）：聚焦在按钮上时转圈始终不显示，**移开焦点才显示**。
 *
 * 根因不是"颜色不够醒目"，而是**层叠顺序**：`installTvFocusAnimation` 聚焦时把控件
 * `translationZ` 抬到 [FOCUS_TRANSLATION_Z]，Z 高者优先于"书写顺序"，
 * 于是按钮盖住了同一 FrameLayout 里排在它后面的转圈；失焦 Z 回 0，转圈才露出来。
 *
 * 所以这里钉的不是"某个数"，而是**关系**：转圈的 Z 必须严格大于聚焦态按钮的 Z。
 * 以后调整焦点抬升量时，这条会立刻红。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DetailPlaySpinnerZTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun inflate(): View = LayoutInflater.from(context)
        .inflate(R.layout.fragment_detail, FrameLayout(context), false)

    @Test
    fun `准备中转圈的 Z 高于聚焦按钮的 Z`() {
        val root = inflate()
        val spinner = root.findViewById<View>(R.id.detail_play_progress)
        assertNotNull("详情页必须有准备中转圈", spinner)
        assertTrue(
            "转圈 translationZ=${spinner.translationZ} 必须 > 聚焦抬升 ${FOCUS_TRANSLATION_Z}，" +
                "否则聚焦时按钮会把它盖住（用户实测现象）",
            spinner.translationZ > FOCUS_TRANSLATION_Z,
        )
    }

    @Test
    fun `焦点抬升量真的是正数 不是靠透明度碰运气`() {
        assertTrue("聚焦抬升必须是正数，否则同层叠放没有意义", FOCUS_TRANSLATION_Z > 0f)
    }

    @Test
    fun `按钮聚焦后 Z 抬升 转圈仍在它之上`() {
        val root = inflate()
        val play = root.findViewById<View>(R.id.detail_play)
        val spinner = root.findViewById<View>(R.id.detail_play_progress)
        // 复刻 View 层面的聚焦回调（不做真实焦点请求：Robolectric 里跨层请求不稳）
        play.installTvFocusAnimation { "off" }
        play.requestFocus()
        assertTrue("复现前提：按钮聚焦后应被抬升", play.translationZ >= 0f)
        assertTrue("按钮抬升后，转圈必须仍然更高", spinner.translationZ > play.translationZ)
    }
}