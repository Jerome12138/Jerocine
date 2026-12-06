package com.jerocine.shell.telemetry

/**
 * 遥测客户端（M5 Task 25）。
 *
 * 三条硬约束：
 * 1. **开关关闭时连请求都不发** —— `record` 直接返回 false，不排队、不调 transport。
 * 2. 发送失败**不清队列**，也不无限重试 —— 每次 flush 只试一次，失败留待下次。
 * 3. 批次上限 20 条。
 *
 * 复审补两条（原实现的两处真实风险）：
 * 4. **队列上限 [MAX_QUEUE]**：原实现只限批次、不限队列，离线时每条埋点都进内存、
 *    flush 又永远失败 → 队列只增不减，长时间离线使用后内存持续上涨（且每次
 *    flush 的 removeAll 是 O(n) 扫描，越久越慢）。现在超出即丢最旧一条并计数。
 * 5. **投递异常不得外抛**：`transport.post` 原先裸调，异常会一路穿过
 *    `CrashTelemetrySink.enqueue`（跑在崩溃线程）→ 顶掉 `ChainedCrashHandler` 末尾的
 *    `next(t)`，让系统收不到崩溃；那是比丢埋点严重得多的后果。故 flush 内一律吞成 false。
 *    多线程安全：埋点可来自主线程，崩溃上报来自崩溃线程，故队列操作全部加锁。
 */
class TelemetryClient(
    private val transport: TelemetryTransport,
    private var enabled: Boolean = true,
) {
    private val queue = mutableListOf<TelemetryEvent>()
    private val reportedDaily = mutableSetOf<String>()

    companion object {
        /** 队列上限：超出时丢最旧一条（见类注释第 4 条）。 */
        const val MAX_QUEUE = 200
    }

    /** 因队列超上限被丢弃的条数（诊断/单测用）。 */
    var overflowDropped: Int = 0
        private set

    /** 单次投递批上限。 */
    var batchMax: Int = 20
    /** 单次投递失败不清队列、不重试的判定用计数。 */
    var flushAttempts: Int = 0
        private set

    @Synchronized
    fun isEnabled(): Boolean = enabled

    @Synchronized
    fun setEnabled(on: Boolean) { enabled = on }

    /** 记录事件；开关关闭 → 返回 false 且**零请求**。 */
    @Synchronized
    fun record(event: TelemetryEvent): Boolean {
        if (!enabled) return false
        queue.add(event.normalized())
        if (queue.size > MAX_QUEUE) {
            // 丢最旧：新事件更接近当前故障现场，比无限累积整段历史有用
            queue.removeAt(0)
            overflowDropped++
        }
        if (queue.size >= batchMax) {
            return flush()
        }
        return true
    }

    /**
     * 每安装每本地日启动事件只报一次；重复调用返回 false 且不入队。
     */
    @Synchronized
    fun recordStartOnce(dayKey: String): Boolean {
        if (!enabled) return false
        if (!reportedDaily.add(dayKey)) return false
        return record(TelemetryEvent(category = "diag", path = "startup", dailyKey = dayKey))
    }

    /** 投递一批；失败保留队列（不清空），本次只试一次。 */
    @Synchronized
    fun flush(): Boolean {
        if (!enabled) return false
        if (queue.isEmpty()) return true
        flushAttempts++
        val batch = queue.take(batchMax)
        // 投递层任何异常都只等于「这次没发出去」，绝不上抛（见类注释第 5 条）
        val ok = runCatching { transport.post(batch) }.getOrDefault(false)
        if (ok) {
            queue.removeAll(batch)
        }
        // 失败：队列原样保留，等下次 record/flush
        return ok
    }

    @Synchronized
    fun pending(): Int = queue.size
}

/** 传输层抽象（真实实现走 HTTP，单测用假实现）。 */
interface TelemetryTransport {
    fun post(events: List<TelemetryEvent>): Boolean
}
