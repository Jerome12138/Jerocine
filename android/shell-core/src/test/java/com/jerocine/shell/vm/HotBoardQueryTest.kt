package com.jerocine.shell.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 热榜筛选 → 查询参数（M6 Task 35 第一轮）。 */
class HotBoardQueryTest {

    @Test
    fun `六组筛选取值`() {
        val q = HotBoardQuery.of(
            board = "net",
            pid = 6,
            year = 2024,
            area = "大陆",
            language = "国语",
            sort = HotBoardQuery.SORT_SCORE,
            page = 3,
        )
        assertEquals("net", q["board"])
        assertEquals("6", q["pid"])
        assertEquals("2024", q["year"])
        assertEquals("大陆", q["area"])
        assertEquals("国语", q["language"])
        assertEquals("score", q["sort"])
        assertEquals("3", q["page"])
    }

    @Test
    fun `显式 sort=hot 原样保留`() {
        assertEquals("hot", HotBoardQuery.of(sort = "hot")["sort"])
    }

    @Test
    fun `sort 缺省落到 hot——单点`() {
        // 缺省逻辑只有 sortOrDefault 一处：调用点各自 `?: "hot"` 会在新入口漏写时静默变榜位序
        assertEquals(HotBoardQuery.SORT_HOT, HotBoardQuery.sortOrDefault(board = null, sort = null))
        assertEquals(HotBoardQuery.SORT_HOT, HotBoardQuery.sortOrDefault(board = "net", sort = "  "))
        assertEquals(HotBoardQuery.SORT_HOT, HotBoardQuery.of()["sort"])
        assertEquals(HotBoardQuery.SORT_HOT, HotBoardQuery.of(board = "net")["sort"])
    }

    @Test
    fun `选具体榜单时 rank 生效`() {
        val q = HotBoardQuery.of(board = "net", sort = HotBoardQuery.SORT_RANK)
        assertEquals("rank", q["sort"])
        assertTrue(HotBoardQuery.sortOptionsFor("net").contains(HotBoardQuery.SORT_RANK))
    }

    @Test
    fun `从具体榜切回全部榜——rank 被移除且 sort 回落 hot`() {
        val q = HotBoardQuery.of(board = null, sort = HotBoardQuery.SORT_RANK)
        assertEquals("hot", q["sort"])
        assertFalse("全部榜单不出现 rank 选项", HotBoardQuery.sortOptionsFor(null).contains(HotBoardQuery.SORT_RANK))
    }

    @Test
    fun `任何筛选变化 page 归 1`() {
        // 调用方一旦改动任一筛选，就该传 page=1；这里钉的是「不传 page 时默认 1、非法值也归 1」
        assertEquals("1", HotBoardQuery.of(board = "net")["page"])
        assertEquals("1", HotBoardQuery.of(board = "net", page = 0)["page"])
        assertEquals("1", HotBoardQuery.of(board = "net", page = -5)["page"])
        assertEquals("1", HotBoardQuery.of(board = "net", sort = "hot")["page"])
    }

    @Test
    fun `未设置字段不入 query`() {
        val q = HotBoardQuery.of()
        assertFalse(q.containsKey("board"))
        assertFalse(q.containsKey("pid"))
        assertFalse(q.containsKey("year"))
        assertFalse(q.containsKey("area"))
        assertFalse(q.containsKey("language"))
        assertEquals(setOf("sort", "page", "size"), q.keys)
    }
}
