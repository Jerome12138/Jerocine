package com.jerocine.shell.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 首页直播卡门控（M6 Task 32 第一轮）。 */
class LiveEntryGateTest {

    @Test
    fun `站点未开启直播时隐藏`() {
        val d = LiveEntryGate.decide(
            sources = LiveSourcesState.Ok(count = 0),
            siteLiveEnabled = false,
            deviceSupports = true,
        )
        assertEquals(false, d.visible)
        assertEquals(LiveHiddenReason.SITE_DISABLED, d.reason)
    }

    @Test
    fun `站点开启但本机设备不满足时隐藏`() {
        val d = LiveEntryGate.decide(
            sources = LiveSourcesState.Ok(count = 3),
            siteLiveEnabled = true,
            deviceSupports = false,
        )
        assertEquals(false, d.visible)
        assertEquals(LiveHiddenReason.DEVICE_UNSUPPORTED, d.reason)
    }

    @Test
    fun `接口失败或超时时仍然可见（fail-open）`() {
        // 直播源接口挂了 ≠ 直播功能没了；隐藏会让用户以为功能被砍
        val failed = LiveEntryGate.decide(
            sources = LiveSourcesState.Failed("timeout"),
            siteLiveEnabled = true,
            deviceSupports = true,
        )
        assertTrue("网络失败必须仍可见", failed.visible)
        assertNull(failed.reason)

        val notRequested = LiveEntryGate.decide(
            sources = LiveSourcesState.NotRequested,
            siteLiveEnabled = true,
            deviceSupports = true,
        )
        assertTrue("还没问到也不能先藏起来", notRequested.visible)
    }

    @Test
    fun `站点开启且设备满足时可见`() {
        val d = LiveEntryGate.decide(LiveSourcesState.Ok(count = 2), siteLiveEnabled = true, deviceSupports = true)
        assertTrue(d.visible)
        assertNull(d.reason)
    }
}
