package com.jerocine.shell.motion

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 动效档位真值表（M3 Task 17）。
 *
 * <p>`MotionPolicy.resolve(mode, tier, systemAnimationOn)`：
 * - `on`  → STATIC（用户关掉动效，恒静态）
 * - `off` → FULL（用户强制完整动效，不看系统与档位）
 * - `auto` → 系统关动画 → STATIC；档位 LITE → STATIC；否则 FULL
 */
class MotionPolicyTest {

    @Test
    fun modeOnIsStatic() {
        assertEquals(MotionTier.STATIC, MotionPolicy.resolve("on", VisualTier.FULL, true))
    }

    @Test
    fun modeOffIsFullRegardlessOfSystemAndTier() {
        assertEquals(MotionTier.FULL, MotionPolicy.resolve("off", VisualTier.LITE, false))
        assertEquals(MotionTier.FULL, MotionPolicy.resolve("off", VisualTier.FULL, true))
    }

    @Test
    fun autoWithSystemAnimationOffIsStatic() {
        assertEquals(MotionTier.STATIC, MotionPolicy.resolve("auto", VisualTier.FULL, false))
    }

    @Test
    fun autoWithLiteTierIsStatic() {
        assertEquals(MotionTier.STATIC, MotionPolicy.resolve("auto", VisualTier.LITE, true))
    }

    @Test
    fun autoWithFullTierAndSystemAnimationOnIsFull() {
        assertEquals(MotionTier.FULL, MotionPolicy.resolve("auto", VisualTier.FULL, true))
    }
}