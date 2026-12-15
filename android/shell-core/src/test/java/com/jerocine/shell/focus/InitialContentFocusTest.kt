package com.jerocine.shell.focus

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 列表页「首次进入聚焦内容」判定（2026-12-13）。
 *
 * 锁三条：有内容才抢；只抢一次；空态不抢（空列表上 requestFocus 没有目标，
 * 会把焦点留在返回按钮，反而让「进入即聚焦内容」失效而不自知）。
 */
class InitialContentFocusTest {

    @Test
    fun `有内容时首次抢焦点`() {
        val claim = InitialContentFocus.Claim()
        assertTrue(claim.claim(hasContent = true))
    }

    @Test
    fun `只抢一次 翻页刷新不再抢`() {
        val claim = InitialContentFocus.Claim()
        assertTrue(claim.claim(hasContent = true))
        // 第二次提交数据（翻页/刷新）不能把用户已经移动过的焦点拽回第一项
        assertFalse(claim.claim(hasContent = true))
        assertFalse(claim.claim(hasContent = true))
    }

    @Test
    fun `空态不抢 也不消耗机会`() {
        val claim = InitialContentFocus.Claim()
        assertFalse("空列表时不应抢焦点", claim.claim(hasContent = false))
        // 空态没消耗掉机会：数据真正到达后仍应抢一次
        assertTrue(claim.claim(hasContent = true))
    }
}