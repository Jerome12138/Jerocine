package com.jerocine.shell.data.cache

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/**
 * 在途合并（M5 Task 27 引入，2026-12-06 复查后改为 suspend 版并真正接线）。
 *
 * 同一个 key 上并发调用只真跑一次 `block`，其余调用者**挂起等待同一结果**。
 *
 * 为什么必须是 suspend 版：初版用 `Thread` + `Object.wait()` 实现，等待者会阻塞调用线程。
 * 它的调用点全在协程里（VM → Repository），阻塞主线程就是卡 UI —— 所以那版写了却不敢接，
 * 一直是死代码。改为 `CompletableDeferred` 后等待者是挂起而非阻塞，接在主线程也无害。
 *
 * 语义（每条都有用例钉住）：
 * 1. 同 key 并发 → `block` 只执行一次，所有调用者拿到同一个值；
 * 2. 不同 key → 各自执行，互不影响；
 * 3. `block` 抛异常 → **所有等待者都收到同一个异常**，且在途表立刻清理（下次可重试）；
 * 4. 完成后再次调用 → **重新执行**（本类不做缓存，缓存是 `ResponseCache` 的职责）；
 * 5. 发起者被取消（页面退出）→ 等待者不跟着被误伤：等待者会自己重跑一次。
 *
 * 纯逻辑、不依赖 Android，可在 `runTest` 里直接测。
 */
class SingleFlight<K, V> {

    private val inFlight: MutableMap<K, CompletableDeferred<V>> = mutableMapOf()

    /** 真正执行过 `block` 的次数（单测用）。 */
    private var executed = 0
    val executions: Int get() = synchronized(inFlight) { executed }

    suspend fun run(key: K, block: suspend () -> V): V = runOnce(key, block, allowRetry = true)

    private suspend fun runOnce(key: K, block: suspend () -> V, allowRetry: Boolean): V {
        val mine: CompletableDeferred<V>?
        val shared: CompletableDeferred<V>
        // 同步块内只做内存 Map 操作、不挂起，故用 synchronized 而非 Mutex 即可
        synchronized(inFlight) {
            val existing = inFlight[key]
            if (existing != null) {
                mine = null
                shared = existing
            } else {
                val created = CompletableDeferred<V>()
                inFlight[key] = created
                executed++
                mine = created
                shared = created
            }
        }

        if (mine != null) {
            return try {
                val value = block()
                synchronized(inFlight) { if (inFlight[key] === mine) inFlight.remove(key) }
                mine.complete(value)
                value
            } catch (t: Throwable) {
                synchronized(inFlight) { if (inFlight[key] === mine) inFlight.remove(key) }
                mine.completeExceptionally(t)
                throw t
            }
        }

        return try {
            shared.await()
        } catch (t: Throwable) {
            // 发起者被取消不该让等待者一起失败（两者可能是不同页面的协程）；重跑一次
            if (allowRetry && t is CancellationException) runOnce(key, block, allowRetry = false) else throw t
        }
    }
}
