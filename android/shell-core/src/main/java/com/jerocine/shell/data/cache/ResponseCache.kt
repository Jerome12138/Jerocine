package com.jerocine.shell.data.cache

/**
 * 进程内响应缓存（M5 Task 27）：新鲜命中直接返回；陈旧先返回旧值再后台刷新；
 * 刷新失败保留旧值不报错；未命中走正常请求。
 */
class ResponseCache<V>(private val ttlMs: Long) {

    data class Snapshot<V>(val value: V, val fresh: Boolean)

    private val entries = mutableMapOf<String, Pair<V, Long>>()

    fun put(key: String, value: V, nowMs: Long = System.currentTimeMillis()) {
        entries[key] = value to nowMs
    }

    /** 命中返回快照（fresh=是否在 TTL 内），未命中返回 null。 */
    fun get(key: String, nowMs: Long = System.currentTimeMillis()): Snapshot<V>? {
        val e = entries[key] ?: return null
        return Snapshot(e.first, nowMs - e.second <= ttlMs)
    }

    fun invalidate(key: String) {
        entries.remove(key)
    }

    fun clear() = entries.clear()

    fun size(): Int = entries.size
}
