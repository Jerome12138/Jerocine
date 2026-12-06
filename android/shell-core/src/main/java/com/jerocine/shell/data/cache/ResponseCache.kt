package com.jerocine.shell.data.cache

/**
 * 进程内响应缓存（M5 Task 27）：新鲜命中直接返回；陈旧先返回旧值再后台刷新；
 * 刷新失败保留旧值不报错；未命中走正常请求。
 */
class ResponseCache<V>(private val ttlMs: Long) {

    data class Snapshot<V>(val value: V, val fresh: Boolean)

    /**
     * 并发约定（M5 复审补）：**这个 map 会被两类线程同时读写** ——
     * 主线程（协程续体里命中/写入）与后台刷新线程（[cachedValue] 的陈旧刷新）。
     * 无同步的 HashMap 在并发写时可能丢条目、甚至在扩容期让读线程死循环，
     * 表现是「刚加载出来的内容又变空」或首页卡住，且极难复现。
     * 故全部入口加锁；锁粒度是单条目操作，不引入新的阻塞面。
     */
    private val entries = java.util.HashMap<String, Pair<V, Long>>()

    /**
     * 本缓存专用的在途合并（见 `FilmRepository.cachedValue`）。放在缓存里而不是做成全局单例：
     * 它按 key 合并，而不同缓存的 V 类型不同，共用一份会需要强制转型。
     */
    internal val singleFlight = SingleFlight<String, V>()

    fun put(key: String, value: V, nowMs: Long = System.currentTimeMillis()) {
        synchronized(entries) { entries[key] = value to nowMs }
    }

    /** 命中返回快照（fresh=是否在 TTL 内），未命中返回 null。 */
    fun get(key: String, nowMs: Long = System.currentTimeMillis()): Snapshot<V>? {
        val e = synchronized(entries) { entries[key] } ?: return null
        return Snapshot(e.first, nowMs - e.second <= ttlMs)
    }

    fun invalidate(key: String) {
        synchronized(entries) { entries.remove(key) }
    }

    fun clear() {
        synchronized(entries) { entries.clear() }
    }

    fun size(): Int = synchronized(entries) { entries.size }
}
