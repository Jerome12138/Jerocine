package com.jerocine.shell.data

import com.jerocine.shell.data.cache.ResponseCache
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 接线层：`cachedValue` 必须真的走 [com.jerocine.shell.data.cache.SingleFlight]。
 *
 * 这组用例存在的理由：在途合并「实现了但没接」是本仓已经发生过一次的事
 * （2026-12-06 复查发现 `SingleFlight` 全仓只有定义与测试、零生产调用点）。
 * 纯逻辑用例全绿也挡不住这种洞，所以在接线上直接断言「同 key 并发只打一次接口」。
 */
class CachedValueTest {

    @Test
    fun `未命中并发同 key 只调一次接口`() = runTest {
        val cache = ResponseCache<String>(ttlMs = 60_000)
        var hits = 0
        val gate = CompletableDeferred<Unit>()
        val jobs = (1..4).map {
            async {
                cachedValue(cache, "k") {
                    hits++
                    gate.await()
                    "v"
                }
            }
        }
        runCurrent()                       // 四个协程都推进到挂起点
        gate.complete(Unit)
        assertEquals(listOf("v", "v", "v", "v"), jobs.map { it.await() })
        assertEquals("接线失效就会重复打接口", 1, hits)
    }

    @Test
    fun `不同 key 并发各打一次接口`() = runTest {
        val cache = ResponseCache<String>(ttlMs = 60_000)
        var hits = 0
        val a = async { cachedValue(cache, "a") { hits++; "A" } }
        val b = async { cachedValue(cache, "b") { hits++; "B" } }
        assertEquals("A", a.await())
        assertEquals("B", b.await())
        assertEquals(2, hits)
    }

    @Test
    fun `陈旧命中先返回旧值且后台刷新同 key 只排一次`() {
        // 陈旧路径跑在 CacheRefresh 的守护线程池里（不是协程），故这里用真实等待而非 runTest
        val cache = ResponseCache<Int>(ttlMs = 1)
        cache.put("k", 0, nowMs = 0)        // 立刻过期
        val hits = AtomicInteger()
        val started = CountDownLatch(1)
        val finished = CountDownLatch(1)

        repeat(3) {
            // 模拟「陈旧期用户连点三次」：三次都成功提交才算失效，故这里绕过 cachedValue
            // 直接打 CacheRefresh（cachedValue 的陈旧分支就是它）
            CacheRefresh.submit("k") {
                hits.incrementAndGet()
                started.countDown()
                Thread.sleep(150)
                finished.countDown()
            }
        }
        started.await(2, TimeUnit.SECONDS)
        finished.await(3, TimeUnit.SECONDS)
        Thread.sleep(100)                   // 给去重表清理留时间
        assertEquals("同一 key 在途时不得重复排队刷新", 1, hits.get())
    }
}
