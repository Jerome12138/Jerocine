package com.jerocine.shell.settings

import com.jerocine.shell.data.SkipSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 跳过片头片尾的取值顺序（M6 Task 36 第一轮）。 */
class SkipPolicyTest {

    @Test
    fun `单片设置优先于全局默认`() {
        val r = SkipPolicy.effective(SkipSetting(intro = 5, outro = 7), SkipSetting(intro = 30, outro = 20))
        assertEquals(5, r.introSec)
        assertEquals(7, r.outroSec)
    }

    @Test
    fun `没有单片设置时用全局默认`() {
        val r = SkipPolicy.effective(single = null, global = SkipSetting(intro = 30, outro = 20))
        assertEquals(30, r.introSec)
        assertEquals(20, r.outroSec)
    }

    @Test
    fun `都没有时落内置默认 90 和 60`() {
        val r = SkipPolicy.effective(single = null, global = null)
        assertEquals(90, r.introSec)
        assertEquals(60, r.outroSec)
        assertEquals(SkipPolicy.DEFAULT_INTRO_SEC, r.introSec)
        assertEquals(SkipPolicy.DEFAULT_OUTRO_SEC, r.outroSec)
    }

    @Test
    fun `关闭跳过时不跳`() {
        val r = SkipPolicy.effective(SkipSetting(intro = 1, outro = 2), SkipSetting(intro = 30, outro = 20), enabled = false)
        assertEquals(0, r.introSec)
        assertEquals(0, r.outroSec)
    }

    @Test
    fun `自动连播默认开且只认显式 0 为关`() {
        assertTrue(SkipPolicy.autoNextEnabled(null))
        assertTrue(SkipPolicy.autoNextEnabled("1"))
        assertFalse(SkipPolicy.autoNextEnabled("0"))
        assertEquals(90_000, SkipPolicy.effective(null, null).introMs)
        assertEquals(60_000, SkipPolicy.effective(null, null).outroMs)
    }
}
