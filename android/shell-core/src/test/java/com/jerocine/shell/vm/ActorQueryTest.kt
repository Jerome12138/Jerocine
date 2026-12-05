package com.jerocine.shell.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** 演员页筛选 → 查询参数映射（M6 Task 34 第一轮）。 */
class ActorQueryTest {

    @Test
    fun `未设置的字段不出现在 query 里`() {
        // 空串参数会让服务端按模糊匹配过滤掉本该显示的片子，所以宁可不传
        val q = ActorQuery.of(name = "张国荣")!!
        assertFalse(q.containsKey("yearFrom"))
        assertFalse(q.containsKey("yearTo"))
        assertFalse(q.containsKey("pid"))
        assertEquals("张国荣", q["name"])
    }

    @Test
    fun `年份区间正常映射`() {
        val q = ActorQuery.of(name = "张国荣", yearFrom = 1990, yearTo = 1999, pid = 6, page = 2)!!
        assertEquals("1990", q["yearFrom"])
        assertEquals("1999", q["yearTo"])
        assertEquals("6", q["pid"])
        assertEquals("2", q["page"])
    }

    @Test
    fun `年份区间反序时交换而不是产出反序 query`() {
        val q = ActorQuery.of(name = "张国荣", yearFrom = 2000, yearTo = 1990)!!
        assertEquals("1990", q["yearFrom"])
        assertEquals("2000", q["yearTo"])
    }

    @Test
    fun `页码从 1 起，非法页码归 1`() {
        assertEquals("1", ActorQuery.of(name = "A", page = 1)!!["page"])
        assertEquals("1", ActorQuery.of(name = "A", page = 0)!!["page"])
        assertEquals("1", ActorQuery.of(name = "A", page = -3)!!["page"])
    }

    @Test
    fun `只有一侧年份时另一侧不出现`() {
        val q = ActorQuery.of(name = "A", yearFrom = 2000)!!
        assertEquals("2000", q["yearFrom"])
        assertFalse(q.containsKey("yearTo"))
    }

    @Test
    fun `姓名必填——空姓名返回 null（不发起无意义请求）`() {
        assertNull(ActorQuery.of(name = "  "))
        assertNull(ActorQuery.of(name = null))
    }
}
