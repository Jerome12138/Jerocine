package com.jerocine.shell.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class CountingTransport : TelemetryTransport {
    val batches = mutableListOf<List<TelemetryEvent>>()
    override fun post(events: List<TelemetryEvent>): Boolean {
        batches.add(events)
        return true
    }
}

/** 崩溃报告落地（M5 Task 26）：开关零入队 / 上限 / 落盘失败不外抛。 */
class CrashTelemetrySinkTest {

    private fun report(msg: String = "boom") =
        ChainedCrashHandler.CrashReport("IllegalStateException", msg, "at X.kt:1")

    @Test
    fun disabledClientEnqueuesNothing() {
        val persisted = mutableListOf<String>()
        val client = TelemetryClient(CountingTransport(), enabled = false)
        val sink = CrashTelemetrySink(client, persist = { persisted.add(it) })
        sink.enqueue(report())
        assertEquals(0, persisted.size)
        assertEquals(0, client.pending())
        assertEquals(0, sink.persisted)
    }

    @Test
    fun capsAtTwentyReportsAndCountsDropped() {
        val persisted = mutableListOf<String>()
        val client = TelemetryClient(CountingTransport())
        val sink = CrashTelemetrySink(client, persist = { persisted.add(it) }, maxReports = 20)
        repeat(25) { sink.enqueue(report("e$it")) }
        assertEquals(20, persisted.size)
        assertEquals(20, sink.persisted)
        assertEquals(5, sink.dropped)
        // 第 20 条触发 client 自动 flush（批上限 20）→ 队列清空
        assertEquals(0, client.pending())
    }

    @Test
    fun persistFailureIsSwallowedButEventStillQueued() {
        val client = TelemetryClient(CountingTransport())
        val sink = CrashTelemetrySink(
            client,
            persist = { throw java.io.IOException("disk full") },
        )
        sink.enqueue(report()) // 不外抛
        assertEquals(0, sink.persisted)
        assertEquals(1, client.pending()) // 落盘失败不影响入队
    }

    @Test
    fun queuedCrashCanBeFlushed() {
        val transport = CountingTransport()
        val client = TelemetryClient(transport)
        val sink = CrashTelemetrySink(client, persist = { })
        repeat(20) { sink.enqueue(report("e$it")) }
        assertTrue(client.flush())
        assertEquals(1, transport.batches.size)
        assertEquals(20, transport.batches[0].size)
        assertEquals(0, client.pending())
    }
}
