package com.jerocine.shell.data.cache

/**
 * 在途合并（M5 Task 27）：同一个 key 上并发调用只真跑一次，其余等待结果。
 *
 * 纯逻辑、线程安全（synchronized），不依赖 Android，可 JVM 单测。
 */
class SingleFlight<K, V> {

    private class Call<V> {
        var done = false
        var value: V? = null
        var error: Throwable? = null
    }

    private val inFlight = mutableMapOf<K, Call<V>>()

    /** 并发执行数（单测用）。 */
    var executions: Int = 0
        private set

    fun run(key: K, block: () -> V): V {
        val call: Call<V>
        synchronized(inFlight) {
            val existing = inFlight[key]
            if (existing != null) {
                call = existing
                // 等别人跑完
                while (!call.done) {
                    (inFlight as java.lang.Object).wait()
                }
                call.error?.let { throw it }
                @Suppress("UNCHECKED_CAST")
                return call.value as V
            }
            call = Call()
            inFlight[key] = call
        }
        executions++
        try {
            val v = block()
            synchronized(inFlight) {
                call.value = v
                call.done = true
                inFlight.remove(key)
                (inFlight as java.lang.Object).notifyAll()
            }
            return v
        } catch (t: Throwable) {
            synchronized(inFlight) {
                call.error = t
                call.done = true
                inFlight.remove(key)
                (inFlight as java.lang.Object).notifyAll()
            }
            throw t
        }
    }
}
