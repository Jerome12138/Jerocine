package com.jerocine.tv.ui.view

import com.jerocine.shell.motion.FocusMotion
import com.jerocine.shell.motion.VisualTier
import com.jerocine.shell.motion.focusMotion
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 焦点动效语义（M3 Task 18）。旧实现把 `auto` 当 `off`（恒有动画），
 * 现按 [com.jerocine.shell.motion.MotionPolicy] 的真值表判定：
 * `auto + LITE` 与 `auto + 系统关动画` 都必须是 STATIC。
 */
class TvFocusTest {

    @Test
    fun fullTierAutoKeepsMotion() {
        assertEquals(FocusMotion.FULL, focusMotion("auto", VisualTier.FULL, true))
    }

    @Test
    fun liteTierAutoIsStatic() {
        assertEquals(FocusMotion.STATIC, focusMotion("auto", VisualTier.LITE, true))
    }

    @Test
    fun systemAnimationOffIsStatic() {
        assertEquals(FocusMotion.STATIC, focusMotion("auto", VisualTier.FULL, false))
    }

    @Test
    fun modeOnIsStaticAndOffIsFullRegardlessOfTier() {
        assertEquals(FocusMotion.STATIC, focusMotion("on", VisualTier.FULL, true))
        assertEquals(FocusMotion.FULL, focusMotion("off", VisualTier.LITE, false))
    }
}