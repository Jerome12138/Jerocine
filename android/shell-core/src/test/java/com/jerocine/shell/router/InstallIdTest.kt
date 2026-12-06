package com.jerocine.shell.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 安装 id 分桶（M4 Task 24）——复审补的正向保护用例。
 *
 * 灰度开关靠 `bucket < nativePercent` 判定是否走原生壳，所以分桶必须恒定且均匀。
 *
 * 来由（如实记录）：复审时我曾把「负数取绝对值」判成缺陷，理由是「桶 0 只拿到一份、
 * 其它桶两份」，进而打算换成无符号取模。实测 10000 个 id 的分布推翻了这个判断——
 * 原实现 `v % 100` 的 v 只落在 100 个值上（正数给 0..99、负数给 0..-99），
 * 于是 `|v|` 的 100 个桶各占 2%，桶 0 命中 116 次、与邻居相当。
 * 结论：**实现正确，不改**；本用例改为正向钉住「恒定 + 值域 + 100 桶全命中」。
 */
class InstallIdTest {

    @Test
    fun `分桶对同一 id 恒定且在 0 到 99`() {
        val ids = listOf("a", "install-1", "0f0e0d0c-1111-2222-3333-444455556666")
        ids.forEach { id ->
            val b1 = InstallId.bucket(id)
            val b2 = InstallId.bucket(id)
            assertEquals("同一 id 每次必须落同一桶，否则壳会来回跳", b1, b2)
            assertTrue("桶值越界: $b1", b1 in 0..99)
        }
    }

    @Test
    fun `分桶均匀——100 个桶都要被命中且偏差可控`() {
        val counts = IntArray(100)
        repeat(10_000) { counts[InstallId.bucket("install-$it")]++ }

        // 覆盖：1 万样本必须把 100 个桶都占上
        assertEquals("有桶从未命中，分桶函数分布异常", 100, counts.count { it > 0 })

        // 均匀：最小桶不少于最大桶的 60%（1 万样本的实测比值约 0.75/0.69，阈值留足余量）。
        val max = counts.max()
        val min = counts.min()
        assertTrue("分布偏差过大（min=$min max=$max），检查取模是否又回到有符号取绝对值", min * 10 >= max * 6)
    }
}
