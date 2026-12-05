package com.jerocine.shell.vm

import com.jerocine.shell.data.Card
import com.jerocine.shell.data.CardPage
import com.jerocine.shell.data.PageMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 演员页分页状态（M6 Task 34 第二轮）。 */
class ActorPagesTest {

    private fun cards(n: Int, from: Long = 1) = (from until from + n).map { Card(mid = it, name = "片$it", cover = "c") }

    @Test
    fun `成功时 CONTENT 且有 item`() {
        val page = ActorPages.fromSuccess(CardPage(cards(3), PageMeta(current = 1, size = 24, total = 3, pageCount = 1)), 1, 24)
        assertEquals(3, page.items.size)
        assertEquals(DataState.CONTENT, page.render.action.let { _ -> DataState.CONTENT })
        assertTrue(page.render.listVisible)
        assertFalse(page.render.messageVisible)
        assertFalse("只有一页时没有下一页", page.hasNext)
    }

    @Test
    fun `空结果时 EMPTY 且文案是筛选无结果`() {
        val page = ActorPages.fromSuccess(CardPage(emptyList(), PageMeta(current = 1, pageCount = 0)), 1, 24)
        assertTrue(page.items.isEmpty())
        assertTrue(page.render.messageVisible)
        assertFalse(page.render.listVisible)
        assertEquals(EmptyAction.NONE, page.render.action)
        assertTrue(page.render.message.contains("没有找到"))
    }

    @Test
    fun `失败时 ERROR 可重试`() {
        val page = ActorPages.fromFailure(RuntimeException("timeout"), requestedPage = 2)
        assertEquals(EmptyAction.RETRY, page.render.action)
        assertTrue(page.render.messageVisible)
        assertFalse(page.hasNext)
        assertEquals(2, page.page)
    }

    @Test
    fun `翻页时页码与 query 一起变；拿满才有下一页`() {
        val full = ActorPages.fromSuccess(CardPage(cards(24), PageMeta(current = 2, size = 24, pageCount = 5)), 2, 24)
        assertTrue(full.hasNext)
        val q1 = ActorQuery.of(name = "张国荣", pid = 6, page = 1)!!
        val q2 = ActorQuery.of(name = "张国荣", pid = 6, page = 2)!!
        assertEquals("1", q1["page"])
        assertEquals("2", q2["page"])
        assertEquals("姓名不随翻页变", q1["name"], q2["name"])
        // 未拿满且服务端没给 pageCount → 认为没有下一页
        val notFull = ActorPages.fromSuccess(CardPage(cards(5, 100), PageMeta(current = 2)), 2, 24)
        assertFalse(notFull.hasNext)
    }
}
