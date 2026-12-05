package com.jerocine.shell.focus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 焦点恢复决策（M6 Task 30 第一轮 · 纯逻辑）。
 *
 * 只钉一件事：**回来时应该把焦点放在哪**。真机上的「回到列表顶部」「恢复到已消失的条目」
 * 都是这一层算错造成的，所以先把它做成纯函数。
 */
class FocusTargetTest {

    private val list = listOf(101L, 102L, 103L, 104L)

    @Test
    fun `原位置仍存在时回到原位，不是回到顶部`() {
        val r = FocusTarget.resolve(FocusAnchor(position = 2, stableId = 103L), list)
        assertEquals(2, r!!.position)
        assertEquals(FocusReason.SAME_POSITION, r.reason)
    }

    @Test
    fun `原位失效但稳定标识仍在时按标识定位（顺序变化或插入新内容）`() {
        // 原位置 1 本来放 102；前面插了一条新片 100，102 从位置 1 挪到位置 2
        val shifted = listOf(100L, 101L, 102L, 103L)
        val r = FocusTarget.resolve(FocusAnchor(position = 1, stableId = 102L), shifted)
        assertEquals(2, r!!.position)
        assertEquals(FocusReason.BY_STABLE_ID, r.reason)
    }

    @Test
    fun `位置与标识都不存在时回到第一项`() {
        // 不是「不设焦点」：TV 端没有焦点等于遥控器按了没反应，用户会以为卡死
        val r = FocusTarget.resolve(FocusAnchor(position = 9, stableId = 999L), list)
        assertEquals(0, r!!.position)
        assertEquals(FocusReason.FIRST_ITEM, r.reason)
    }

    @Test
    fun `空列表返回 null，调用方据此不设焦点`() {
        // 不能强行把 index=0 设到空列表上——那会得到一个指向不存在条目的请求
        assertNull(FocusTarget.resolve(FocusAnchor(position = 0, stableId = 101L), emptyList()))
        assertNull(FocusTarget.resolve(FocusAnchor(position = 3, stableId = null), emptyList()))
    }
}
