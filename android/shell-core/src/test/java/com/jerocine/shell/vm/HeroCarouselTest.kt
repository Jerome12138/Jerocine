package com.jerocine.shell.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * hero 轮播索引推进（M6 Task 31 第一轮 · 纯逻辑）。
 *
 * 轮播的 bug 几乎都在索引上：末项越界、只有一项时自转、数据换新后旧索引越界。
 * 返回值约定：**合法索引或 null**，绝不返回 -1（-1 会在某个调用点被当索引用，
 * 那时崩溃信息离根因很远）。
 */
class HeroCarouselTest {

    @Test
    fun `正常推进`() {
        assertEquals(1, HeroCarousel.next(current = 0, itemCount = 3))
        assertEquals(2, HeroCarousel.next(current = 1, itemCount = 3))
    }

    @Test
    fun `环绕——末项推进到首项`() {
        assertEquals(0, HeroCarousel.next(current = 2, itemCount = 3))
        assertEquals(0, HeroCarousel.next(current = 4, itemCount = 5))
    }

    @Test
    fun `只有一项时不推进`() {
        // null 而不是 0：调用方据此不重绘，否则每 5 秒闪一次像卡住
        assertNull(HeroCarousel.next(current = 0, itemCount = 1))
    }

    @Test
    fun `数据换新后索引归零`() {
        // 旧索引 7 对上新列表 3 项 → 越界，必须归零而不是 clamp 到 2（clamp 会显示错的那张）
        assertEquals(0, HeroCarousel.afterDataChanged(itemCount = 3))
    }

    @Test
    fun `空列表返回 null`() {
        assertNull(HeroCarousel.next(current = 0, itemCount = 0))
        assertNull(HeroCarousel.afterDataChanged(itemCount = 0))
    }

    // ---- prev（2026-12-13 用户：左右都能切，左到头把焦点交给历史区）----

    @Test
    fun `prev 退到上一张`() {
        assertEquals(1, HeroCarousel.prev(2, 5))
        assertEquals(0, HeroCarousel.prev(1, 5))
    }

    @Test
    fun `prev 在第一张时返回 null —— 调用方据此把焦点交给左边`() {
        // null 是唯一信号：不切换，焦点左移（不返回 -1 这种哨兵值）
        assertNull(HeroCarousel.prev(0, 5))
    }

    @Test
    fun `prev 不环绕`() {
        // 第一张继续往前不该绕到最后一张：用户要的是「到头了去左边」，不是「跳到末尾」
        assertNull(HeroCarousel.prev(0, 3))
    }

    @Test
    fun `prev 不足两张或未初始化时返回 null`() {
        assertNull(HeroCarousel.prev(0, 1))
        assertNull(HeroCarousel.prev(null, 5))
    }

    @Test
    fun `prev 越界索引按环绕归一`() {
        // 7 % 5 = 2 → 上一张 1
        assertEquals(1, HeroCarousel.prev(7, 5))
    }
}
