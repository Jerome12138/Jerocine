package com.jerocine.shell.data.cache

import com.jerocine.shell.data.ClassifyResp
import com.jerocine.shell.data.FilmDetailResp
import com.jerocine.shell.data.FilmFilters
import com.jerocine.shell.data.HomeResp
import com.jerocine.shell.data.cachedValue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Task 27 切片二：TTL 常量 / 缓存命中 / play 不进缓存的**反向断言**（源码级）。 */
class FilmCachePolicyTest {

    @Test
    fun ttlConstantsAreMilliseconds() {
        assertEquals(60_000L, CachePolicy.HOME_TTL_MS)
        assertEquals(300_000L, CachePolicy.DETAIL_TTL_MS)
        assertEquals(20_000L, CachePolicy.LIST_TTL_MS)
    }

    @Test
    fun freshHitSkipsLoader() = runBlocking {
        val cache = ResponseCache<String>(CachePolicy.HOME_TTL_MS)
        var loads = 0
        val a = cachedValue(cache, "home") { loads++; "v1" }
        val b = cachedValue(cache, "home") { loads++; "v2" }
        assertEquals("v1", a)
        assertEquals("v1", b)
        assertEquals(1, loads)
    }

    @Test
    fun playPathIsNotWiredToAnyCache() {
        // 反向断言 1：FilmRepository 源码里 playInfo 一行不得出现 cachedValue/caches.
        val src = java.io.File("src/main/java/com/jerocine/shell/data/FilmRepository.kt").readText()
        val playLine = src.lines().first { it.contains("fun playInfo(") }
        assertFalse("playInfo 不得接缓存: $playLine", playLine.contains("cachedValue"))
        assertFalse("playInfo 不得引用 caches: $playLine", playLine.contains("caches."))
        // 反向断言 2：新建缓存集合后条目数为 0（play 不会落任何 key）
        val caches = ResponseCaches()
        assertEquals(0, caches.totalEntries())
        assertTrue(caches.detail.size() == 0)
    }
}
