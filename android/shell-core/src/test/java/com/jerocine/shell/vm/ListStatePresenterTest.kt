package com.jerocine.shell.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Search / History 空态与错误态（M6 Task 28 第三轮）。 */
class ListStatePresenterTest {

    @Test
    fun searchNoResultHasNoRetryEntry() {
        val empty = ListStatePresenter.search(false, null, 0, "没有找到相关影片", "换个关键字试试")
        assertEquals(true, empty.messageVisible)
        assertEquals(EmptyAction.NONE, empty.action)
        assertTrue(empty.message.contains("没有找到相关影片"))
    }

    @Test
    fun searchErrorIsRetryableAndTextDiffers() {
        val err = ListStatePresenter.search(false, RuntimeException("timeout"), 0, "没有找到相关影片", "")
        val empty = ListStatePresenter.search(false, null, 0, "没有找到相关影片", "")
        assertEquals(EmptyAction.RETRY, err.action)
        assertNotEquals("错误文案不能等于空态文案", err.message, empty.message)
    }

    @Test
    fun searchContentHidesMessage() {
        val r = ListStatePresenter.search(false, null, 2, "t", "d")
        assertEquals(true, r.listVisible)
        assertEquals(false, r.messageVisible)
    }

    @Test
    fun historyNeedLoginNotRetry() {
        val r = ListStatePresenter.history(itemCount = 0, hasLiveEntry = false, loggedIn = false)
        assertEquals(EmptyAction.LOGIN, r.action)
        assertTrue(r.message.contains("登录"))
    }

    @Test
    fun historyLoggedInEmptyHasNoAction() {
        val r = ListStatePresenter.history(0, false, loggedIn = true)
        assertEquals(EmptyAction.NONE, r.action)
        assertEquals(ListStatePresenter.TEXT_HISTORY_EMPTY, r.message)
    }
}
