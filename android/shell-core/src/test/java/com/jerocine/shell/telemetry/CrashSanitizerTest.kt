package com.jerocine.shell.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 崩溃链路（M5 Task 26）：不吞异常 / 不阻塞 / URL 脱敏。 */
class CrashSanitizerTest {

    @Test
    fun signedUrlQueryValuesAreMasked() {
        val out = CrashSanitizer.sanitizeUrl("https://cdn.example.com/a/b.m3u8?sign=abc123&expires=99&token=XYZ")
        assertEquals("https://cdn.example.com/a/b.m3u8?sign=***&expires=***&token=***", out)
        assertFalse(out.contains("abc123"))
        assertFalse(out.contains("XYZ"))
    }

    @Test
    fun urlInsideMessageIsMasked() {
        val msg = "play failed: https://x.example/v/1.m3u8?token=secret&x=2"
        val out = CrashSanitizer.sanitize(msg)
        assertTrue(out.startsWith("play failed: https://x.example/v/1.m3u8?token=***"))
        assertFalse(out.contains("secret"))
    }

    @Test
    fun exceptionStillReachesDefaultChain() {
        var defaultGot: Throwable? = null
        val enqueued = mutableListOf<ChainedCrashHandler.CrashReport>()
        val h = ChainedCrashHandler(
            next = { e -> defaultGot = e },
            executor = { r -> r.run() },
            enqueue = { r -> enqueued.add(r) },
        )
        val boom = IllegalStateException("boom https://x.example/p.m3u8?sign=zzz")
        h.handle(boom)
        // 1) 原异常确实交回默认链（同一个实例）
        assertEquals(boom, defaultGot)
        // 2) 入队内容已脱敏
        assertEquals(1, enqueued.size)
        assertFalse(enqueued[0].message.contains("zzz"))
    }

    @Test
    fun enqueueFailureDoesNotSwallowException() {
        var defaultGot: Throwable? = null
        val h = ChainedCrashHandler(
            next = { e -> defaultGot = e },
            executor = { r -> r.run() },
            enqueue = { throw RuntimeException("queue broken") },
        )
        val boom = RuntimeException("x")
        h.handle(boom)
        assertEquals(boom, defaultGot) // 入队炸了也必须交回
    }
}
