package com.jerocine.shell.telemetry

/**
 * 遥测客户端（M5 Task 25）。
 *
 * 三条硬约束：
 * 1. **开关关闭时连请求都不发** —— `record` 直接返回 false，不排队、不调 transport。
 * 2. 发送失败**不清队列**，也不无限重试 —— 每次 flush 只试一次，失败留待下次。
 * 3. 批次上限 20 条。
 */
class TelemetryClient(
    private val transport: TelemetryTransport,
    private var enabled: Boolean = true,
) {
    private val queue = mutableListOf<TelemetryEvent>()
    private val reportedDaily = mutableSetOf<String>()

    /** 单次投递批上限。 */
    var batchMax: Int = 20
    /** 单次投递失败不清队列、不重试的判定用计数。 */
    var flushAttempts: Int = 0
        private set

    fun isEnabled(): Boolean = enabled

    fun setEnabled(on: Boolean) { enabled = on }

    /** 记录事件；开关关闭 → 返回 false 且**零请求**。 */
    fun record(event: TelemetryEvent): Boolean {
        if (!enabled) return false
        queue.add(event.normalized())
        if (queue.size >= batchMax) {
            return flush()
        }
        return true
    }

    /**
     * 每安装每本地日启动事件只报一次；重复调用返回 false 且不入队。
     */
    fun recordStartOnce(dayKey: String): Boolean {
        if (!enabled) return false
        if (!reportedDaily.add(dayKey)) return false
        return record(TelemetryEvent(category = "diag", path = "startup", dailyKey = dayKey))
    }

    /** 投递一批；失败保留队列（不清空），本次只试一次。 */
    fun flush(): Boolean {
        if (!enabled) return false
        if (queue.isEmpty()) return true
        flushAttempts++
        val batch = queue.take(batchMax)
        val ok = transport.post(batch)
        if (ok) {
            queue.removeAll(batch)
        }
        // 失败：队列原样保留，等下次 record/flush
        return ok
    }

    fun pending(): Int = queue.size
}

/** 传输层抽象（真实实现走 HTTP，单测用假实现）。 */
interface TelemetryTransport {
    fun post(events: List<TelemetryEvent>): Boolean
}
