package com.jerocine.shell.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 冷启动「继续观看」提示（2026-12-14）。
 *
 * 逐条对齐 web `App.vue` 的 `maybePromptResume`：每次冷启动一次、无历史不提示、
 * 正文是「上次看到《片名》第 N 集, 是否继续?」。
 */
class ResumePromptTest {

    @Test
    fun `有历史时给出 web 同款文案`() {
        val c = ResumePrompt.plan(
            name = "现在就出发第4季",
            mid = 155858,
            episodeLabel = "第 12 集",
            episodeIndex = 11,
            once = ResumePrompt.Once(),
        )
        assertEquals("继续观看", c!!.title)
        assertEquals("上次看到《现在就出发第4季》第 12 集, 是否继续?", c.desc)
        assertEquals(155858L, c.mid)
    }

    @Test
    fun `集名为空时回退第 N 集`() {
        val c = ResumePrompt.plan("泥面人", 1L, "", 0, ResumePrompt.Once())!!
        assertEquals("上次看到《泥面人》第 1 集, 是否继续?", c.desc)
    }

    @Test
    fun `没有历史不提示`() {
        assertNull(ResumePrompt.plan("", 0L, "", 0, ResumePrompt.Once()))
    }

    @Test
    fun `缺 mid 不提示`() {
        // 宁可没有提示，也不要弹一个点不动的「继续观看」
        assertNull(ResumePrompt.plan("泥面人", 0L, "第 1 集", 0, ResumePrompt.Once()))
    }

    @Test
    fun `每次冷启动只提示一次`() {
        val once = ResumePrompt.Once()
        assertTrue(ResumePrompt.plan("泥面人", 1L, "第 1 集", 0, once) != null)
        once.markPrompted()
        assertNull(ResumePrompt.plan("泥面人", 1L, "第 1 集", 0, once))
    }
}