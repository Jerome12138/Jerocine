package com.jerocine.tv.ui

import android.view.View
import android.widget.ProgressBar
import androidx.test.core.app.ApplicationProvider
import com.jerocine.tv.R
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 详情页「立即播放」按钮内的准备中转圈（2026-12-15 用户反馈）。
 *
 * 用户原话：「转圈在聚焦状态不显示，焦点移走才显示」，并明确**不要改按钮底色**。
 *
 * 第一版判断是"白色弧线叠亮渐变看不见"，于是给转圈加了半透明圆底 —— 用户否掉了这个做法
 * （"不要改背景底色，不好看"）。真正的原因是**层叠顺序**，见 [DetailPlaySpinnerZTest]：
 * 聚焦时按钮 translationZ 被抬到 8，压住了同格里排在它后面的转圈。
 *
 * 这里保留布局位置契约（同格、靠右内端），不再断言任何"对比底"。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DetailPlayProgressTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `转圈不加背景底 靠层叠顺序保证可见`() {
        val root = View.inflate(context, R.layout.fragment_detail, null)
        val progress = root.findViewById<ProgressBar>(R.id.detail_play_progress)
        assertNotNull("详情页必须有准备中转圈", progress)
        // 用户明确不要"给转圈加半透明圆底"这种做法（"不要改背景底色，不好看"）。
        // 可见性由翻译 Z 保证（DetailPlaySpinnerZTest），而不是靠加底色。
        assertNull("转圈不应自带背景底（2026-12-15 用户明确否掉）", progress.background)
    }

    @Test
    fun `转圈叠在播放按钮同一格 且靠右内端`() {
        val root = View.inflate(context, R.layout.fragment_detail, null)
        val play = root.findViewById<View>(R.id.detail_play)
        val progress = root.findViewById<ProgressBar>(R.id.detail_play_progress)
        val playParent = play.parent as View
        assertTrue(
            "转圈必须与播放按钮同格（同一父容器），不能排到收藏右边",
            progress.parent === playParent,
        )
        val lp = progress.layoutParams as? android.widget.FrameLayout.LayoutParams
        assertNotNull(lp)
        val gravity = lp!!.gravity
        assertEquals(
            "靠右内端：竖直居中 + 水平靠右",
            android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.END,
            gravity and (android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.END),
        )
    }
}