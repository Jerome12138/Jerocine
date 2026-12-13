package com.jerocine.shell.data.cache

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 首页落盘快照（2026-12-13）。
 *
 * 针对的现象：每次冷启动首屏都是灰色骨架块 —— 内存缓存进程一死就没了。
 * 这里锁住「写入能被读回」「过期必须拒」「损坏不能崩」「写入是原子替换」四条。
 */
class SnapshotCacheTest {

    private fun tempFile(): File =
        Files.createTempDirectory("snap").resolve("home.v1.json").toFile()

    @Test
    fun `写入后可读回原 payload`() {
        val f = tempFile()
        val cache = SnapshotCache(f)
        cache.save("""{"rows":[]}""", nowMs = 1000)
        // 写入 1000、读取 2000 → age=1000，maxAge 2000 内应有效
        assertEquals("""{"rows":[]}""", cache.load(maxAgeMs = 2000, nowMs = 2000))
    }

    @Test
    fun `过期返回 null - 陈榜单不再当内容`() {
        val f = tempFile()
        val cache = SnapshotCache(f)
        cache.save("payload", nowMs = 1000)
        assertNull("超过 maxAge 必须返回 null，让调用方走正常加载", cache.load(maxAgeMs = 100, nowMs = 5000))
        // 边界：刚好等于 maxAge 视为仍有效（避免误解成「晚 1ms 就失效」）
        assertEquals("payload", cache.load(maxAgeMs = 4000, nowMs = 5000))
    }

    @Test
    fun `文件不存在返回 null 而不是抛`() {
        assertNull(SnapshotCache(tempFile()).load(maxAgeMs = 1000))
    }

    @Test
    fun `损坏内容返回 null 而不是抛`() {
        val f = tempFile()
        f.writeText("这不是快照格式")
        assertNull(SnapshotCache(f).load(maxAgeMs = Long.MAX_VALUE))
        // 首行不是数字
        f.writeText("abc\npayload")
        assertNull(SnapshotCache(f).load(maxAgeMs = Long.MAX_VALUE))
        // 只有时间戳、没有 payload
        f.writeText("1000\n")
        assertNull(SnapshotCache(f).load(maxAgeMs = Long.MAX_VALUE, nowMs = 1001))
    }

    @Test
    fun `时钟回拨 - 未来时间戳仍可读`() {
        val f = tempFile()
        val cache = SnapshotCache(f)
        cache.save("payload", nowMs = 10_000)
        // now 比写入时间还早：age 为负，不能因为负数就判过期
        assertEquals("payload", cache.load(maxAgeMs = 1000, nowMs = 5000))
    }

    @Test
    fun `重复写入是替换而不是追加`() {
        val f = tempFile()
        val cache = SnapshotCache(f)
        cache.save("first", nowMs = 1000)
        cache.save("second", nowMs = 2000)
        assertEquals("second", cache.load(maxAgeMs = 5000, nowMs = 3000))
        // 临时文件不能残留（否则下次 rename 会打架）
        val leftovers = f.parentFile.listFiles()?.filter { it.name.endsWith(".tmp") } ?: emptyList()
        assertTrue("不应残留 .tmp 文件，实际：$leftovers", leftovers.isEmpty())
    }

    @Test
    fun `clear 后读不到`() {
        val f = tempFile()
        val cache = SnapshotCache(f)
        cache.save("payload")
        cache.clear()
        assertNull(cache.load(maxAgeMs = Long.MAX_VALUE))
    }
}