package com.jerocine.shell.vm

import com.jerocine.shell.data.Card
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 详情页相关推荐的选择逻辑（M6 Task 33 第一轮）。 */
class DetailRelatedTest {

    private fun card(mid: Long, name: String = "片$mid") = Card(mid = mid, name = name, cover = "http://c/$mid.jpg")

    @Test
    fun `正常筛选`() {
        val out = DetailRelatedPicker.pick(listOf(card(2), card(3), card(4)), currentMid = 1)
        assertEquals(listOf(2L, 3L, 4L), out.map { it.mid })
    }

    @Test
    fun `过滤当前片自己——按 mid 判定，不按标题`() {
        // 同名不同片很常见：标题相同的「真推荐」必须留下，只剔掉 mid 相同的那条
        val sameTitleOther = Card(mid = 9, name = "同名片", cover = "c9")
        val self = Card(mid = 1, name = "同名片", cover = "c1")
        val out = DetailRelatedPicker.pick(listOf(self, sameTitleOther), currentMid = 1)
        assertEquals(listOf(9L), out.map { it.mid })
    }

    @Test
    fun `按 mid 去重`() {
        val out = DetailRelatedPicker.pick(listOf(card(2), card(2), card(2)), currentMid = 1)
        assertEquals(1, out.size)
    }

    @Test
    fun `上限截断`() {
        val many = (10L..40L).map { card(it) }
        val out = DetailRelatedPicker.pick(many, currentMid = 1)
        assertEquals(DetailRelatedPicker.MAX_ITEMS, out.size)
        assertEquals(10L, out.first().mid)
    }

    @Test
    fun `空输入返回空列表（调用方据此整行隐藏）`() {
        assertTrue(DetailRelatedPicker.pick(emptyList(), currentMid = 1).isEmpty())
        assertTrue(DetailRelatedPicker.pick(null, currentMid = 1).isEmpty())
    }

    @Test
    fun `无效项被剔除——mid 小于等于 0 或无封面`() {
        val out = DetailRelatedPicker.pick(
            listOf(Card(mid = 0, name = "无mid"), Card(mid = -3, name = "负mid"), card(5), Card(mid = 6, name = "无封面")),
            currentMid = 1,
        )
        assertEquals(listOf(5L), out.map { it.mid })
    }
}
