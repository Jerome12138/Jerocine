package com.jerocine.shell.data.cache

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 进程内缓存 + 在途合并（M5 Task 27）。 */
class ResponseCacheTest {

    @Test
    fun freshHitDoesNotCallLoader() {
        val c = ResponseCache<String>(ttlMs = 60_000)
        c.put("home", "v1", nowMs = 1000)
        var loads = 0
        val snap = c.get("home", nowMs = 2000)
        if (snap == null || !snap.fresh) { loads++; }
        assertEquals(0, loads)
        assertEquals("v1", snap!!.value)
    }

    @Test
    fun staleHitReturnsOldValueAndIsMarkedStale() {
        val c = ResponseCache<String>(ttlMs = 60_000)
        c.put("home", "old", nowMs = 1000)
        val snap = c.get("home", nowMs = 100_000)!!
        assertEquals("old", snap.value)
        assertFalse(snap.fresh) // 陈旧：调用方先返回旧值再后台刷新
    }

    @Test
    fun missingKeyReturnsNull() {
        assertNull(ResponseCache<String>(1000).get("nope"))
    }

    @Test
    fun invalidateDropsEntry() {
        val c = ResponseCache<String>(1000)
        c.put("k", "v")
        c.invalidate("k")
        assertNull(c.get("k"))
    }

    @Test
    fun singleFlightMergesConcurrentCalls() {
        val sf = SingleFlight<String, Int>()
        val results = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val threads = (1..8).map {
            Thread {
                results.add(sf.run("home") {
                    Thread.sleep(50)
                    42
                })
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(8, results.size)
        assertTrue(results.all { it == 42 })
        assertEquals(1, sf.executions) // 只真跑一次
    }

    @Test
    fun singleFlightPropagatesError() {
        val sf = SingleFlight<String, Int>()
        try {
            sf.run("k") { throw IllegalStateException("boom") }
            throw AssertionError("should throw")
        } catch (e: IllegalStateException) {
            assertEquals("boom", e.message)
        }
    }
}
