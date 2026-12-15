package com.jerocine.shell.vm

import com.jerocine.shell.data.Card
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下拉加载（无限滚动）纯逻辑用例 —— 对应「各页面不要分页按钮，滚到底自动加载」。
 * 先红后绿：本文件先于三个列表页接线写。
 */
class InfinitePagesTest {

    private fun cards(ids: LongArray) = ids.map { Card(mid = it, name = "片$it", cover = "c") }

    @Test
    fun `还有下一页且未在途时 到底部附近触发加载`() {
        assertTrue(
            InfinitePages.shouldLoadMore(
                lastVisiblePosition = 11,
                itemCount = 12,
                hasNext = true,
                loading = false,
            ),
        )
        assertTrue(
            InfinitePages.shouldLoadMore(
                lastVisiblePosition = 10,
                itemCount = 12,
                hasNext = true,
                loading = false,
            ),
        )
    }

    @Test
    fun `离底部还远时不触发`() {
        assertFalse(
            InfinitePages.shouldLoadMore(
                lastVisiblePosition = 3,
                itemCount = 48,
                hasNext = true,
                loading = false,
            ),
        )
    }

    @Test
    fun `没有下一页不触发`() {
        assertFalse(
            InfinitePages.shouldLoadMore(11, 12, hasNext = false, loading = false),
        )
    }

    @Test
    fun `已有在途加载不重复触发`() {
        assertFalse(
            InfinitePages.shouldLoadMore(11, 12, hasNext = true, loading = true),
        )
    }

    @Test
    fun `空列表不触发`() {
        assertFalse(
            InfinitePages.shouldLoadMore(0, 0, hasNext = true, loading = false),
        )
    }

    @Test
    fun `追加按 mid 去重`() {
        val existing = cards(longArrayOf(1, 2, 3))
        val next = cards(longArrayOf(3, 4, 5))
        val merged = InfinitePages.append(existing, next)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), merged.map { it.mid })
        assertEquals(5, merged.size)
    }

    @Test
    fun `追加空页保持原列表`() {
        val existing = cards(longArrayOf(1, 2))
        assertSame(existing, InfinitePages.append(existing, emptyList()))
    }

    @Test
    fun `原列表为空时直接取下一页`() {
        val next = cards(longArrayOf(7, 8))
        assertEquals(next, InfinitePages.append(emptyList(), next))
    }

    @Test
    fun `底部文案三种状态`() {
        assertEquals("加载中…", InfinitePages.footerText(hasNext = true, loading = true))
        assertEquals("", InfinitePages.footerText(hasNext = true, loading = false))
        assertEquals("没有更多了", InfinitePages.footerText(hasNext = false, loading = false))
    }

    private fun assertSame(expected: Any?, actual: Any?) =
        assertEquals(expected, actual)
}