package com.jerocine.shell.data.cache

import java.io.File

/**
 * 界面数据的**落盘快照**（2026-12-13）。
 *
 * 解决的现象：每次冷启动首屏都是灰色骨架块 —— 因为 [ResponseCache] 只活在内存里，
 * 进程一死就清空，用户每次打开都要重新等网络。首页这种「一天内几乎不变」的数据，
 * 应该先用上次的快照把界面填满，再后台刷新。
 *
 * 设计取舍：
 * - **单文件 + 首行时间戳**：内容是任意 JSON 字符串，用一行 `毫秒时间戳\n` 作头，
 *   不引入额外序列化层（payload 本身就是服务端 JSON，包一层再解析只会多一次失败面）。
 * - **原子替换**：先写 `.tmp` 再 rename。直接覆写时若进程被杀，会留下半截 JSON，
 *   下次冷启动解析失败 → 又回到灰色骨架，等于白做。
 * - **不在这里做 TTL 判断之外的策略**：过期与否由调用方给 `maxAgeMs`，
 *   刷新策略（有网先显示旧的、再拉新的）属于 ViewModel 的职责。
 * - 纯 `java.io`，不碰 Android：可单测，也不违反 core 的 R4/R5（禁 Context）。
 */
class SnapshotCache(private val file: File) {

    /** 写入快照。任何 IO 异常都吞掉：缓存失败绝不能让业务失败。 */
    fun save(payload: String, nowMs: Long = System.currentTimeMillis()) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(nowMs.toString() + "\n" + payload)
            if (!tmp.renameTo(file)) {
                // 某些文件系统 rename 到已存在目标会失败，退一步直接覆盖
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    /**
     * 读取快照。
     *
     * @param maxAgeMs 超过这个时长视为过期，返回 null（调用方走正常的加载态）
     * @return payload；文件不存在 / 格式损坏 / 过期 一律 null
     */
    fun load(maxAgeMs: Long, nowMs: Long = System.currentTimeMillis()): String? {
        if (!file.isFile) return null
        val raw = runCatching { file.readText() }.getOrNull() ?: return null
        val nl = raw.indexOf('\n')
        if (nl <= 0) return null
        val stamp = raw.substring(0, nl).toLongOrNull() ?: return null
        val age = nowMs - stamp
        // 未来时间戳（时钟回拨）也接受：总比什么都没有强
        if (age > maxAgeMs) return null
        val payload = raw.substring(nl + 1)
        return payload.ifBlank { null }
    }

    fun clear() {
        runCatching { file.delete() }
    }
}