package com.jerocine.shell.vm

import com.jerocine.shell.vm.*

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsModelTest {
    // 服务器地址归一化的用例已随实现下沉到 player-core(见 ServerUrlTest)

    @Test
    fun labelsReduceMotionModes() {
        assertEquals("自动", reduceMotionLabel("auto"))
        assertEquals("减少", reduceMotionLabel("on"))
        assertEquals("完整", reduceMotionLabel("off"))
    }

    /**
     * 自动档要显示实际解析出的档位 —— 用户反馈「看不出自动用的是哪种 UI」。
     */
    @Test
    fun reduceMotionLabelWithTierShowsResolvedTierForAuto() {
        assertEquals("自动 · 精简（LITE）", reduceMotionLabelWithTier("auto", liteTier = true))
        assertEquals("自动 · 完整（FULL）", reduceMotionLabelWithTier("auto", liteTier = false))
        // 手动档不受档位影响
        assertEquals("减少", reduceMotionLabelWithTier("on", liteTier = true))
        assertEquals("完整", reduceMotionLabelWithTier("off", liteTier = false))
    }
}
