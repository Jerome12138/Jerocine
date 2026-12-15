package com.jerocine.shell.motion

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 视觉档位判定规则的边界用例（M3 Task 17）。
 *
 * <p>阈值单一来源 = [VisualTierResolver]；本测试把 D1 + D6 的口径钉死：
 * - LITE：`sdkInt < 24` **或** 总内存 < 2 GiB
 * - FULL：两者同时达标
 * - **D6：内存读不到（0 字节）= 不达标 → LITE**（不能当达标，否则老设备被送进会崩的 Web 壳）
 */
class VisualTierResolverTest {

    private val gib = 1024L * 1024L * 1024L

    @Test
    fun sdkBelow24IsLite() {
        assertEquals(VisualTier.LITE, VisualTierResolver.resolve(23, 4 * gib))
    }

    @Test
    fun sdk24WithEnoughMemoryIsFull() {
        assertEquals(VisualTier.FULL, VisualTierResolver.resolve(24, 4 * gib))
    }

    @Test
    fun memoryExactlyTwoGibIsFull() {
        // 边界：>= 2 GiB 即达标（与「小于 2 GiB 才 LITE」逐字一致）
        assertEquals(VisualTier.FULL, VisualTierResolver.resolve(30, 2 * gib))
    }

    @Test
    fun memoryBelowTwoGibIsLite() {
        assertEquals(VisualTier.LITE, VisualTierResolver.resolve(30, 2 * gib - 1))
    }

    @Test
    fun memoryReadAsZeroIsLite() {
        // D6 已定：读到 0 = 不达标（走 LITE/原生），不能当作达标
        assertEquals(VisualTier.LITE, VisualTierResolver.resolve(30, 0))
    }
}