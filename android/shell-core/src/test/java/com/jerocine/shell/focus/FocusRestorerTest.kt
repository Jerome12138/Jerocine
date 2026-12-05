package com.jerocine.shell.focus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** 焦点恢复执行层（M6 Task 30 第二轮）。 */
class FocusRestorerTest {

    @Test
    fun `恢复失败不抛出`() {
        val restorer = FocusRestorer()
        restorer.record(position = 1, stableId = 102L)
        // 列表已清空：不能抛，也不能请求焦点
        val outcome = restorer.restore(
            stableIds = emptyList(),
            scroll = { error("不应调用 scroll") },
            focus = { error("不应调用 focus") },
        )
        assertNull(outcome)

        // 有目标但视图尚未就绪（focus 回调内部炸）也不能抛
        val o2 = restorer.restore(
            stableIds = listOf(101L, 102L),
            scroll = { throw IllegalStateException("not committed") },
            focus = { throw NullPointerException("viewHolder null") },
        )
        assertEquals(1, o2!!.position)
        assertFalse("焦点没请求成功要如实返回 false，不能假装成功", o2.focusGranted)
    }

    @Test
    fun `恢复在提交后执行——scroll 先于 focus，且回调按位置调用`() {
        val restorer = FocusRestorer()
        restorer.record(position = 2, stableId = 103L)
        val events = mutableListOf<String>()
        val outcome = restorer.restore(
            stableIds = listOf(101L, 102L, 103L),
            scroll = { pos -> events += "scroll:$pos" },
            focus = { pos -> events += "focus:$pos"; true },
        )
        assertEquals(listOf("scroll:2", "focus:2"), events)
        assertEquals(FocusReason.SAME_POSITION, outcome!!.reason)
    }
}
