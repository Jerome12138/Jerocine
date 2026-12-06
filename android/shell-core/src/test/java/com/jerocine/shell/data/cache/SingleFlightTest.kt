package com.jerocine.shell.data.cache

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 在途合并（2026-12-06 改为 suspend 版后的用例集）。
 *
 * 为什么这些用例重要：合并一旦失效，用户连点刷新就会发多次同参请求（弱网下放大成
 * 「越点越慢」）；而合并一旦**过度**，就会把不同 key 的结果串在一起。所以两个方向都要钉。
 */
class SingleFlightTest {

    @Test
    fun `同 key 并发只真跑一次`() = runTest {
        val sf = SingleFlight<String, Int>()
        val gate = CompletableDeferred<Unit>()
        var hits = 0
        val jobs = (1..5).map {
            async {
                sf.run("home") {
                    hits++
                    gate.await()
                    42
                }
            }
        }
        runCurrent()                       // 让 5 个协程都推进到挂起点
        gate.complete(Unit)
        val results = jobs.map { it.await() }
        assertEquals("同一 key 并发只能真跑一次", 1, hits)
        assertEquals(1, sf.executions)
        assertTrue(results.all { it == 42 })
    }

    @Test
    fun `不同 key 各自执行互不影响`() = runTest {
        val sf = SingleFlight<String, Int>()
        var hits = 0
        val a = async { sf.run("a") { hits++; 1 } }
        val b = async { sf.run("b") { hits++; 2 } }
        assertEquals(1, a.await())
        assertEquals(2, b.await())
        assertEquals(2, hits)
        assertEquals(2, sf.executions)
    }

    @Test
    fun `异常传播给所有等待者且之后可重试`() = runTest {
        val sf = SingleFlight<String, Int>()
        val gate = CompletableDeferred<Unit>()
        var attempts = 0
        val first = async {
            runCatching {
                sf.run("k") {
                    attempts++
                    gate.await()
                    throw IllegalStateException("boom")
                }
            }
        }
        val second = async { runCatching { sf.run("k") { attempts++; 2 } } }
        runCurrent()
        gate.complete(Unit)
        assertTrue("发起者应收到异常", first.await().exceptionOrNull() is IllegalStateException)
        val secondResult = second.await()
        // 等待者要么收到同一异常，要么（在途表清理后）自己成功重跑
        assertTrue(
            "等待者必须拿到明确结果：同一异常或重跑成功，不能悬着",
            secondResult.exceptionOrNull() is IllegalStateException || secondResult.getOrNull() == 2,
        )
        // 关键：异常之后在途表必须清理，后续调用能重新尝试
        assertEquals(9, sf.run("k") { 9 })
    }

    @Test
    fun `完成后再次调用会重新执行`() = runTest {
        val sf = SingleFlight<String, Int>()
        var hits = 0
        assertEquals(1, sf.run("k") { hits++; 1 })
        assertEquals(2, sf.run("k") { hits++; 2 })
        assertEquals("本类不做缓存，缓存是 ResponseCache 的职责", 2, hits)
    }

    @Test
    fun `发起者被取消时等待者自行重跑而不是陪葬`() = runTest {
        val sf = SingleFlight<String, Int>()
        val firstGate = CompletableDeferred<Unit>()
        val owner = launch {
            sf.run("k") {
                firstGate.await()
                1
            }
        }
        runCurrent()
        val waiterStarted = CompletableDeferred<Unit>()
        val waiter = async {
            sf.run("k") {
                waiterStarted.complete(Unit)
                2
            }
        }
        runCurrent()
        owner.cancelAndJoin()               // 发起者被取消（例如页面退出）
        runCurrent()
        assertEquals(2, waiter.await())
        assertTrue("等待者应已自行重跑，而不是跟着被取消", waiterStarted.isCompleted)
    }

    @Test
    fun `等待者自身被取消时不会把在途结果弄成悬空`() = runTest {
        val sf = SingleFlight<String, Int>()
        val gate = CompletableDeferred<Unit>()
        var hits = 0
        val owner = async {
            sf.run("k") {
                hits++
                gate.await()
                7
            }
        }
        runCurrent()
        val waiter = async { sf.run("k") { hits++; 8 } }
        runCurrent()
        waiter.cancel()                      // 等待者先走
        gate.complete(Unit)
        assertEquals(7, owner.await())
        assertEquals("等待者取消不应让发起者重复装载", 1, hits)
    }
}
