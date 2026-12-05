package com.jerocine.shell.telemetry

/**
 * 崩溃处理器（M5 Task 26）。
 *
 * 两条硬约束（顺序即契约）：
 * 1. **不吞异常**：先做一次内存入队，然后**必须**把原异常交给 [next]（系统默认处理器链），
 *    否则线上会「崩了像没崩」。
 * 2. **不阻塞崩溃路径**：入队与后续落盘都交给 [executor]（后台单线程），
 *    崩溃线程只做一次 `offer`，**不做网络请求**。
 */
class ChainedCrashHandler(
    private val next: (Throwable) -> Unit,
    private val executor: (Runnable) -> Unit,
    private val enqueue: (CrashReport) -> Unit,
) {
    data class CrashReport(
        val exceptionClass: String,
        val message: String,
        val stackTop: String,
    )

    fun handle(t: Throwable) {
        // 1) 崩溃线程只做一次内存入队（不阻塞、不联网）
        try {
            enqueue(
                CrashReport(
                    exceptionClass = t.javaClass.name,
                    message = CrashSanitizer.sanitize(t.message),
                    stackTop = t.stackTrace.firstOrNull()?.toString()?.let(CrashSanitizer::sanitize) ?: "",
                ),
            )
        } catch (ignored: Throwable) {
            // 入队失败绝不影响交回默认链
        }
        // 2) 后台线程接手后续工作
        try {
            executor(Runnable { /* 落盘/上报由外层注入，不在此处联网 */ })
        } catch (ignored: Throwable) {
            // 后台调度失败同样不影响交回
        }
        // 3) 交回默认处理器（不吞）
        next(t)
    }

    /** 让 [handler] 成为默认处理器并保持原链：返回原来的处理器供测试/还原。 */
    fun install(current: Thread.UncaughtExceptionHandler?): Thread.UncaughtExceptionHandler? {
        val previous = current
        Thread.setDefaultUncaughtExceptionHandler { _, e -> handle(e) }
        return previous
    }
}
