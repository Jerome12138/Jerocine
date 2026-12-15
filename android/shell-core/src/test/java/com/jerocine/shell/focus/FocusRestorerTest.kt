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
            scroll = { _, _ -> error("不应调用 scroll") },
            focus = { error("不应调用 focus") },
        )
        assertNull(outcome)

        // 有目标但视图尚未就绪（focus 回调内部炸）也不能抛
        val o2 = restorer.restore(
            stableIds = listOf(101L, 102L),
            scroll = { _, _ -> throw IllegalStateException("not committed") },
            focus = { throw NullPointerException("viewHolder null") },
        )
        assertEquals(1, o2!!.position)
        assertFalse("焦点没请求成功要如实返回 false，不能假装成功", o2.focusGranted)
    }

    /**
     * item7 回归保护：恢复必须把**记录时的像素偏移**一起传给滚动回调。
     * 只传位置会让「回到同一部影片但可视区域跳走」重演。
     */
    @Test
    fun `恢复时把记录到的偏移一起传下去`() {
        val restorer = FocusRestorer()
        restorer.record(position = 3, stableId = 104L, offset = -56)
        var gotPos = -1
        var gotOff = Int.MIN_VALUE
        restorer.restore(
            stableIds = listOf(101L, 102L, 103L, 104L),
            scroll = { pos, off -> gotPos = pos; gotOff = off },
            focus = { true },
        )
        assertEquals(3, gotPos)
        assertEquals("偏移丢了就等于把锚点项对齐到视口顶部，滚动位置会变", -56, gotOff)
    }

    /**
     * 锚点已不在列表里（被删/换数据）时会回退到第一项，
     * 此时**不能**套用旧偏移 —— 否则「恢复失败」会表现成「列表被莫名滚走一段」。
     */
    @Test
    fun `回退到第一项时偏移必须归零`() {
        val restorer = FocusRestorer()
        restorer.record(position = 7, stableId = 999L, offset = -120)
        var gotPos = -1
        var gotOff = Int.MIN_VALUE
        val outcome = restorer.restore(
            stableIds = listOf(101L, 102L, 103L),
            scroll = { pos, off -> gotPos = pos; gotOff = off },
            focus = { true },
        )
        assertEquals(0, gotPos)
        assertEquals(FocusReason.FIRST_ITEM, outcome!!.reason)
        assertEquals("回退条目与原锚点无关，旧偏移必须归零", 0, gotOff)
    }

    @Test
    fun `恢复在提交后执行——scroll 先于 focus，且回调按位置调用`() {
        val restorer = FocusRestorer()
        restorer.record(position = 2, stableId = 103L)
        val events = mutableListOf<String>()
        val outcome = restorer.restore(
            stableIds = listOf(101L, 102L, 103L),
            scroll = { pos, off -> events += "scroll:$pos@$off" },
            focus = { pos -> events += "focus:$pos"; true },
        )
        assertEquals(listOf("scroll:2@0", "focus:2"), events)
        assertEquals(FocusReason.SAME_POSITION, outcome!!.reason)
    }
}
