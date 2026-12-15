package com.jerocine.shell.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 空态/错误态真值表（M6 Task 28）。 */
class DataStateResolverTest {

    @Test
    fun loadingWins() {
        val v = DataStateResolver.resolve(loading = true, error = null, itemCount = 0, loggedIn = false, isSearch = false)
        assertEquals(DataState.LOADING, v.state)
        assertNull(v.reason)
    }

    @Test
    fun errorIsNotReportedAsEmpty() {
        // 核心一条：有异常 + 0 条 → 必须 ERROR（可重试），绝不能是「暂无内容」
        val v = DataStateResolver.resolve(loading = false, error = RuntimeException("net"), itemCount = 0, loggedIn = true, isSearch = false)
        assertEquals(DataState.ERROR, v.state)
        assertTrue(v.retryable)
        assertNull(v.reason)
    }

    @Test
    fun contentWhenItemsPresent() {
        val v = DataStateResolver.resolve(false, null, itemCount = 3, loggedIn = true, isSearch = false)
        assertEquals(DataState.CONTENT, v.state)
        assertFalse(v.retryable)
    }

    @Test
    fun emptyNoDataIsNotRetryable() {
        val v = DataStateResolver.resolve(false, null, 0, loggedIn = true, isSearch = false)
        assertEquals(DataState.EMPTY, v.state)
        assertEquals(EmptyReason.NO_DATA, v.reason)
        assertFalse("空数据不该给重试按钮", v.retryable)
    }

    @Test
    fun emptySearchNoResult() {
        val v = DataStateResolver.resolve(false, null, 0, loggedIn = true, isSearch = true)
        assertEquals(EmptyReason.SEARCH_NO_RESULT, v.reason)
    }

    @Test
    fun emptyNotLoggedInTakesPrecedence() {
        val v = DataStateResolver.resolve(false, null, 0, loggedIn = false, isSearch = true)
        assertEquals(EmptyReason.NOT_LOGGED_IN, v.reason)
    }
}

/** 首页三态渲染决策（M6 Task 28 第二轮）。 */
class HomeStatePresenterTest {

    @Test
    fun `错误态与空态的展示文案不相同`() {
        val err = HomeStatePresenter.presentHome(loading = false, error = RuntimeException("timeout"), itemCount = 0)
        val empty = HomeStatePresenter.presentHome(loading = false, error = null, itemCount = 0)
        assertEquals(true, err.messageVisible)
        assertEquals(true, empty.messageVisible)
        assertTrue("错误与空态文案不能相同", err.message != empty.message)
        assertTrue(err.message.startsWith(HomeStatePresenter.TEXT_ERROR))
        assertEquals(HomeStatePresenter.TEXT_EMPTY, empty.message)
    }

    @Test
    fun `错误态可重试而空态无可重试入口`() {
        val err = HomeStatePresenter.presentHome(loading = false, error = RuntimeException("net"), itemCount = 0)
        val empty = HomeStatePresenter.presentHome(loading = false, error = null, itemCount = 0)
        assertEquals(true, err.retryVisible)
        assertEquals(false, empty.retryVisible)
    }

    @Test
    fun `LOADING 时 skeletonVisible=true 且 progressVisible=false`() {
        val loading = HomeStatePresenter.presentHome(true, null, 0)
        assertEquals(true, loading.skeletonVisible)
        assertFalse("骨架替代转圈，不是叠加", loading.progressVisible)
        assertEquals(false, loading.sectionsVisible)
    }

    @Test
    fun `CONTENT、EMPTY、ERROR 时 skeletonVisible=false`() {
        val content = HomeStatePresenter.presentHome(false, null, 3)
        val empty = HomeStatePresenter.presentHome(false, null, 0)
        val error = HomeStatePresenter.presentHome(false, RuntimeException("net"), 0)
        assertFalse(content.skeletonVisible)
        assertFalse(empty.skeletonVisible)
        assertFalse(error.skeletonVisible)
    }

    @Test
    fun contentAndLoadingDoNotShowMessage() {
        val content = HomeStatePresenter.presentHome(false, null, 3)
        assertEquals(true, content.sectionsVisible)
        assertEquals(false, content.messageVisible)
        assertEquals(false, content.retryVisible)
        val loading = HomeStatePresenter.presentHome(true, null, 0)
        assertEquals(false, loading.messageVisible)
    }
}
