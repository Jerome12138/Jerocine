package com.jerocine.shell.vm

import com.jerocine.shell.data.Card
import com.jerocine.shell.data.CardPage
import com.jerocine.shell.data.PageMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 热榜页分页状态（M6 Task 35 第二轮）。 */
class HotBoardPagesTest {

    private fun cards(n: Int, from: Long = 1) = (from until from + n).map { Card(mid = it, name = "片$it", cover = "c") }

    @Test
    fun `成功时 CONTENT`() {
        val p = HotBoardPages.fromSuccess(CardPage(cards(3), PageMeta(pageCount = 1)), 1, HotBoardQuery.PAGE_SIZE)
        assertTrue(p.render.listVisible)
        assertFalse(p.render.messageVisible)
        assertFalse(p.hasNext)
    }

    @Test
    fun `空时 EMPTY 不可重试`() {
        val p = HotBoardPages.fromSuccess(CardPage(emptyList(), PageMeta(pageCount = 0)), 1, HotBoardQuery.PAGE_SIZE)
        assertTrue(p.render.messageVisible)
        assertEquals(EmptyAction.NONE, p.render.action)
    }

    @Test
    fun `失败时 ERROR 可重试`() {
        val p = HotBoardPages.fromFailure(RuntimeException("timeout"), 2)
        assertEquals(EmptyAction.RETRY, p.render.action)
        assertFalse(p.hasNext)
        assertEquals(2, p.page)
    }

    @Test
    fun `筛选变化重置 page`() {
        // 任何筛选改动 → 调用方必须回到第 1 页
        assertEquals("1", HotBoardQuery.of(board = "net", sort = "hot", page = 1)["page"])
        val p = HotBoardPages.fromSuccess(CardPage(cards(2), PageMeta(pageCount = 1)), 1, HotBoardQuery.PAGE_SIZE)
        assertEquals(1, p.page)
    }

    @Test
    fun `拿满才算有下一页`() {
        val full = HotBoardPages.fromSuccess(
            CardPage(cards(HotBoardQuery.PAGE_SIZE), PageMeta(pageCount = 5)), 2, HotBoardQuery.PAGE_SIZE,
        )
        assertTrue(full.hasNext)
        val notFull = HotBoardPages.fromSuccess(
            CardPage(cards(5, 100), PageMeta()), 2, HotBoardQuery.PAGE_SIZE,
        )
        assertFalse("没拿满且服务端没给 pageCount 就没有下一页，不再多请求一次", notFull.hasNext)
    }
}
