package com.jerocine.shell.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeTransport : TelemetryTransport {
    val batches = mutableListOf<List<TelemetryEvent>>()
    var ok = true
    override fun post(events: List<TelemetryEvent>): Boolean {
        batches.add(events)
        return ok
    }
}

/** 遥测客户端（M5 Task 25）：开关零请求 / 截断 / 批上限 / 失败不清队列。 */
class TelemetryClientTest {

    @Test
    fun disabledSendsZeroRequests() {
        val t = FakeTransport()
        val c = TelemetryClient(t, enabled = false)
        assertFalse(c.record(TelemetryEvent(category = "diag", path = "startup")))
        assertFalse(c.flush())
        assertEquals(0, t.batches.size)
        assertEquals(0, c.pending())
    }

    @Test
    fun columnsAreTruncatedToWidths() {
        val e = TelemetryEvent(
            category = "c".repeat(100),
            path = "p".repeat(300),
            label = "l".repeat(300),
            sessionId = "s".repeat(100),
        ).normalized()
        assertEquals(64, e.category.length)
        assertEquals(255, e.path.length)
        assertEquals(255, e.label.length)
        assertEquals(64, e.sessionId.length)
    }

    @Test
    fun batchFlushesAtTwenty() {
        val t = FakeTransport()
        val c = TelemetryClient(t)
        for (i in 1..19) c.record(TelemetryEvent(category = "diag", label = "e$i"))
        assertEquals(0, t.batches.size)
        c.record(TelemetryEvent(category = "diag", label = "e20"))
        assertEquals(1, t.batches.size)
        assertEquals(20, t.batches[0].size)
        assertEquals(0, c.pending())
    }

    @Test
    fun failureKeepsQueueAndRetriesOncePerFlush() {
        val t = FakeTransport().apply { ok = false }
        val c = TelemetryClient(t)
        c.record(TelemetryEvent(category = "diag", label = "x"))
        assertFalse(c.flush())
        assertEquals(1, c.flushAttempts)
        assertEquals(1, c.pending())      // 不清队列
        assertEquals(1, t.batches.size)   // 不自动重试
    }

    @Test
    fun startupReportedOncePerDay() {
        val t = FakeTransport()
        val c = TelemetryClient(t)
        assertTrue(c.recordStartOnce("2026-12-05"))
        assertFalse(c.recordStartOnce("2026-12-05"))
        assertEquals(1, c.pending())
    }
}
