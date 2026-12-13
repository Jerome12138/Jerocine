package com.jerocine.shell.vm

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 榜单文案（2026-12-13）。
 *
 * 断言值全部对照 web `src/utils/format.ts` 的既有 spec：
 * 「热门电影 + 1 → 电影 No.1」「未知榜 + 3 → 热榜 No.3」「位次 0 → 空串」。
 */
class HotBoardLabelsTest {

    @Test
    fun `卡片角标用短名 + 位次`() {
        assertEquals("电影 No.1", HotBoardLabels.cardText(1, "热门电影"))
        assertEquals("综艺 No.2", HotBoardLabels.cardText(2, "热门综艺"))
        assertEquals("动漫 No.12", HotBoardLabels.cardText(12, "热门动漫"))
    }

    @Test
    fun `未命中的榜单回落热榜 不裸露长名`() {
        // web format.ts: 未命中的榜单统一回落「热榜」
        assertEquals("热榜 No.3", HotBoardLabels.cardText(3, "某个没登记的新榜单"))
        assertEquals("热榜 No.5", HotBoardLabels.cardText(5, ""))
        assertEquals("热榜 No.1", HotBoardLabels.cardText(1, null))
    }

    @Test
    fun `位次为 0 时角标为空 不显示`() {
        assertEquals("", HotBoardLabels.cardText(0, "热门电影"))
        assertEquals("", HotBoardLabels.cardText(-1, "热门电影"))
    }

    @Test
    fun `详情页 badge 带豆瓣前缀与完整榜名`() {
        assertEquals("豆瓣·热门综艺 No.2", HotBoardLabels.badge(2, "热门综艺"))
        // 位次离开榜名没有意义 → 空串
        assertEquals("", HotBoardLabels.badge(2, ""))
        assertEquals("", HotBoardLabels.badge(0, "热门综艺"))
    }

    @Test
    fun `详情页全名缺失时回落热榜`() {
        assertEquals("热门综艺", HotBoardLabels.full("热门综艺"))
        assertEquals("热榜", HotBoardLabels.full(""))
        assertEquals("热榜", HotBoardLabels.full(null))
    }

    @Test
    fun `短名会裁掉首尾空白`() {
        assertEquals("电影 No.1", HotBoardLabels.cardText(1, "  热门电影  "))
    }
}