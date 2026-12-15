package com.jerocine.shell.vm

/**
 * 「先用快照填充界面，再后台刷新」的通用顺序（2026-12-13）。
 *
 * 为什么单独抽出来：这段顺序有三条容易写错的约束，写在 ViewModel 里就很难测：
 * 1. **快照必须先发**（哪怕马上要被覆盖）——否则骨架屏已经画出来了，缓存等于没做；
 * 2. **刷新失败要保留快照**——网络断了不该把已经显示的内容清空成错误页；
 * 3. **没有快照才进加载态**。
 *
 * 把它做成收两个 suspend loader + 一个 emit 回调的纯函数，用假 loader 即可断言执行顺序。
 */
object CacheFirst {

    /** emit 的来源：快照 / 网络 */
    enum class Source { SNAPSHOT, REMOTE }

    /**
     * @param loadSnapshot 读快照；无快照返回 null（不抛）
     * @param loadRemote   走网络；可抛
     * @param emit         回调 (数据, 来源)。**快照先调、网络后调**
     * @return true = 至少发过一次数据；false = 什么都没发（调用方应进加载态）
     */
    suspend fun <T> run(
        loadSnapshot: suspend () -> T?,
        loadRemote: suspend () -> T,
        emit: suspend (T, Source) -> Unit,
    ): Boolean {
        val snapshot = runCatching { loadSnapshot() }.getOrNull()
        if (snapshot != null) emit(snapshot, Source.SNAPSHOT)
        val remote = runCatching { loadRemote() }
        if (remote.isSuccess) {
            emit(remote.getOrThrow(), Source.REMOTE)
        } else if (snapshot == null) {
            // 快照也没有、网络也失败 —— 交给调用方（它需要发错误态，含 retry 语义）
            throw remote.exceptionOrNull() ?: IllegalStateException("remote load failed")
        }
        // 有快照时网络失败：静默保留快照，不抛（用户仍能看到内容）
        return snapshot != null || remote.isSuccess
    }
}