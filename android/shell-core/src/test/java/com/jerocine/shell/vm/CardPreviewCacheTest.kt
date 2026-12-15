package com.jerocine.shell.vm

import com.jerocine.shell.data.Card
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * 卡片预览缓存（2026-12-13）。
 *
 * 这是详情页渐进式加载的取数来源：卡片绑定登记、详情页按 mid 取回。
 * 锁四条：能取回 / 无效卡不登记 / 取不到返回 null（详情页据此退回骨架）/ 容量上限生效。
 */
class CardPreviewCacheTest {

    @Before
    fun setup() = CardPreviewCache.clear()

    @Test
    fun `绑定后能按 mid 取回片名与封面`() {
        CardPreviewCache.remember(Card(mid = 1001, name = "现在就出发第4季", cover = "https://c/1.webp"))
        val p = CardPreviewCache.get(1001)
        assertNotNull("登记过的卡片必须能取回", p)
        assertEquals("现在就出发第4季", p!!.name)
        assertEquals("https://c/1.webp", p.cover)
    }

    @Test
    fun `mid 无效或名字为空时不登记`() {
        CardPreviewCache.remember(Card(mid = 0, name = "无身份", cover = "x"))
        CardPreviewCache.remember(Card(mid = 1002, name = "", cover = "x"))
        assertNull("mid 为 0 不该占用缓存", CardPreviewCache.get(0))
        assertNull("空片名不该占用缓存", CardPreviewCache.get(1002))
    }

    @Test
    fun `取不到时返回 null —— 详情页据此退回整屏骨架`() {
        assertNull("没登记过必须返回 null，不能编一个空预览出来", CardPreviewCache.get(999999))
    }

    @Test
    fun `容量上限生效 最旧的被淘汰`() {
        // 容量 200：塞 210 条，最前面 10 条应被淘汰，最后一条必须还在
        (1..210).forEach { CardPreviewCache.remember(Card(mid = it.toLong(), name = "影片$it", cover = "c$it")) }
        assertNull("超出容量后最旧的应被淘汰", CardPreviewCache.get(1))
        assertNotNull("最新登记的一定还在", CardPreviewCache.get(210))
    }
}