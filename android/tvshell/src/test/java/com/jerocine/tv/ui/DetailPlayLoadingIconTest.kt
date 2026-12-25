package com.jerocine.tv.ui

import android.graphics.drawable.Animatable
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.jerocine.tv.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 详情页「播放」按钮加载态图标（2026-12-25 用户口径）：
 * 准备中转圈不再叠在按钮右侧（旧方案 ProgressBar + Z 抬升已删）——
 * 加载时把按钮左侧的播放图标换成旋转 loading（[R.drawable.jc_ic_loading]）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DetailPlayLoadingIconTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun inflate(): View = LayoutInflater.from(context)
        .inflate(R.layout.fragment_detail, FrameLayout(context), false)

    @Test
    fun `旧方案控件已删除 不允许叠层转圈回潮`() {
        // 控件已删, R.id 不存在 —— 改读布局文本防回潮（布局在模块 src 目录, 路径稳定）
        val layout = java.io.File("src/main/res/layout/fragment_detail.xml")
        assertTrue("fragment_detail.xml 必须存在", layout.isFile)
        assertFalse(
            "detail_play_progress 已随旧方案删除, 若重新出现即回潮（用户口径: 图标替换制）",
            layout.readText().contains("detail_play_progress"),
        )
    }

    @Test
    fun `空闲态按钮左图标是播放图标`() {
        val play = inflate().findViewById<Button>(R.id.detail_play)
        assertNotNull(play)
        val icon = play.compoundDrawablesRelative.firstOrNull()
        assertNotNull("播放按钮必须有左侧图标", icon)
        // jc_ic_play 是 vector(静态), 不是动画
        assertFalse("空闲态不应是动画图标", icon is Animatable)
    }

    @Test
    fun `jc_ic_loading 是 24dp 且可自转的动画图标`() {
        val d = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.jc_ic_loading)
        assertNotNull(d)
        assertTrue("loading 图标必须可动画(转圈)", d is Animatable)
        assertEquals(24, d!!.intrinsicWidth)
        assertEquals(24, d.intrinsicHeight)
        (d as Animatable).start()
        (d as Animatable).stop()
    }
@Test
    fun `setPlaySpinner 必须先挂 drawable 再 start`() {
        // 2026-12-25 真机实锤不转: compound drawable 的 Callback 在 setCompoundDrawables 时才挂上,
        // 先 start 的话旋转帧 invalidate 无人接收 = 永不转。防回潮: 顺序由源码断言钉死。
        val src = java.io.File("src/main/java/com/jerocine/tv/ui/view/DetailFragment.kt").readText()
        val setLine = src.lines().indexOfFirst { it.contains("setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.jc_ic_loading") }
        val startLine = src.lines().indexOfFirst { it.contains(")?.start()") || it.contains(")?.start();") }
        assertTrue("找不到 setCompoundDrawables(jc_ic_loading)", setLine >= 0)
        assertTrue("找不到 loading 的 start() 调用", startLine >= 0)
        assertTrue(
            "start() 必须发生在 setCompoundDrawables 之后(否则 drawable 无 callback 永不转)",
            startLine > setLine,
        )
    }
}
