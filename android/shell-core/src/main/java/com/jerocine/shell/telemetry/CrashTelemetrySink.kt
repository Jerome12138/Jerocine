package com.jerocine.shell.telemetry

/**
 * 崩溃报告落地（M5 Task 26）。
 *
 * 三条契约：
 * 1. **开关判在入队处**（不是注册时）：注册时机与开关可能不同时刻，关闭后新的崩溃不得入队。
 * 2. **上限 [maxReports]**：同进程连续崩溃（崩溃循环）超出即丢弃并计数，避免写爆存储。
 * 3. **落盘失败就地吞**：见 [enqueue] 内注释 —— 这是全仓唯一"该吞"的地方。
 */
class CrashTelemetrySink(
    private val client: TelemetryClient,
    private val persist: (String) -> Unit,
    private val maxReports: Int = 20,
) {
    var dropped: Int = 0
        private set
    var persisted: Int = 0
        private set
    private var accepted: Int = 0

    fun enqueue(report: ChainedCrashHandler.CrashReport) {
        // 1) 关闭即静默：不入队、不落盘、不计数
        if (!client.isEnabled()) return
        // 2) 上限
        if (accepted >= maxReports) {
            dropped++
            return
        }
        accepted++
        // 3) 落盘
        try {
            persist(report.exceptionClass + "|" + report.message + "|" + report.stackTop)
            persisted++
        } catch (t: Throwable) {
            // ⚠️ 这里**故意吞异常，不要"修"**：本方法跑在崩溃线程上，
            // 写盘若外抛会顶掉 ChainedCrashHandler 末尾的 next(t) —— 变成"崩了但系统没收到"，
            // 那比丢一条崩溃报告严重得多。别处的"不许吞"规则不适用于此处。
        }
        // 4) 入遥测队列（字段已在 ChainedCrashHandler 内脱敏）
        //    这里同样必须吞：本方法跑在崩溃线程上，入队若抛（队列满时的裁剪、投递层异常）
        //    会一路顶掉 ChainedCrashHandler 末尾的 next(t)，让系统收不到这次崩溃 ——
        //    与上面写盘同一个理由，不是"漏了个 try"。
        try {
            client.record(
                TelemetryEvent(
                    category = "crash",
                    label = report.exceptionClass,
                    extra = mapOf("message" to report.message),
                ),
            )
        } catch (t: Throwable) {
            // 有意吞（见上）
        }
    }
}
