package com.jerocine.shell.vm

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「先快照、后网络」的执行顺序（2026-12-13）。
 *
 * 锁三条：快照先发；网络失败保留快照；两者都没有才抛（调用方进错误态）。
 */
class CacheFirstTest {

    @Test
    fun `快照先发 网络后发`() = runTest {
        val seen = mutableListOf<Pair<String, CacheFirst.Source>>()
        val ok = CacheFirst.run(
            loadSnapshot = { "old" },
            loadRemote = { "new" },
            emit = { v, src -> seen += v to src },
        )
        assertTrue(ok)
        assertEquals(
            listOf("old" to CacheFirst.Source.SNAPSHOT, "new" to CacheFirst.Source.REMOTE),
            seen,
        )
    }

    @Test
    fun `无快照时只发网络`() = runTest {
        val seen = mutableListOf<Pair<String, CacheFirst.Source>>()
        CacheFirst.run(
            loadSnapshot = { null },
            loadRemote = { "new" },
            emit = { v, src -> seen += v to src },
        )
        assertEquals(listOf("new" to CacheFirst.Source.REMOTE), seen)
    }

    @Test
    fun `网络失败但有快照 - 保留快照且不抛`() = runTest {
        val seen = mutableListOf<Pair<String, CacheFirst.Source>>()
        val ok = CacheFirst.run(
            loadSnapshot = { "old" },
            loadRemote = { throw IllegalStateException("断网") },
            emit = { v, src -> seen += v to src },
        )
        assertTrue("有快照就算成功（界面有内容）", ok)
        assertEquals("断网不能让已显示的内容消失", listOf("old" to CacheFirst.Source.SNAPSHOT), seen)
    }

    @Test
    fun `无快照且网络失败 - 必须抛出交给错误态`() = runTest {
        val seen = mutableListOf<String>()
        val error = runCatching {
            CacheFirst.run<String>(
                loadSnapshot = { null },
                loadRemote = { throw IllegalStateException("断网了") },
                emit = { v, _ -> seen += v },
            )
        }.exceptionOrNull()
        assertTrue("应抛出原始异常，由调用方发 Error 态（含重试入口）", error != null)
        assertEquals("断网了", error!!.message)
        assertTrue(seen.isEmpty())
    }

    @Test
    fun `读快照自己抛异常时按无快照处理`() = runTest {
        val seen = mutableListOf<Pair<String, CacheFirst.Source>>()
        val ok = CacheFirst.run(
            loadSnapshot = { throw IllegalStateException("文件损坏炸了") },
            loadRemote = { "new" },
            emit = { v, src -> seen += v to src },
        )
        assertTrue(ok)
        assertEquals("快照读失败不能阻断网络", listOf("new" to CacheFirst.Source.REMOTE), seen)
    }
}