package com.jerocine.shell.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** hero 自动轮播计时决策（M6 Task 31 第二轮）。 */
class HeroTimingTest {

    @Test
    fun `到点判定`() {
        assertFalse(HeroTiming.isDue(nowMs = 5999, deadlineMs = 6000))
        assertTrue(HeroTiming.isDue(nowMs = 6000, deadlineMs = 6000))
    }

    @Test
    fun `手动切换后从手动那一刻重新计时`() {
        val startedAt = 1_000L
        val first = HeroTiming.nextDeadline(startedAt)
        assertEquals(7_000L, first)
        // 用户在第 5.5 秒手动切了一张：新 deadline 必须是 5500+6000，而不是沿用 7000
        val manualAt = 5_500L
        val afterManual = HeroTiming.nextDeadline(manualAt)
        assertEquals(11_500L, afterManual)
        assertTrue("手动后不应在旧的 7000ms 立刻触发", afterManual > first)
        assertFalse(HeroTiming.isDue(nowMs = 7_000, deadlineMs = afterManual))
    }

    @Test
    fun `进入停止态停表，且少于两张不转`() {
        assertTrue(HeroTiming.shouldStop(itemCount = 5, inStoppedState = true))
        assertTrue(HeroTiming.shouldStop(itemCount = 1, inStoppedState = false))
        assertFalse(HeroTiming.shouldStop(itemCount = 2, inStoppedState = false))
    }
}
