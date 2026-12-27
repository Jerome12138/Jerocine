package com.jerocine.tv.update

import android.content.Intent
import android.net.Uri
import com.jerocine.player.update.ApkUpdater
import com.jerocine.shell.update.InstallPermissionNav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 「安装未知应用」多级兜底跳转的 Intent 形状（2026-12-27，雷鸟电视「点了没反应」）。
 *
 * 锁三件事：
 * 1. action 原样取自 InstallPermissionNav 路线表（顺序/值不被装配层改掉）；
 * 2. 按应用定权的路线（安装未知应用 + package / 应用详情 + package）必须带 `package:<pkg>`；
 * 3. 一律带 FLAG_ACTIVITY_NEW_TASK（隐式外部 Intent 不带它，部分系统会直接拒绝）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ApkUpdaterIntentTest {

    private val pkg = "art.jerocine.app"

    @Test
    fun `每条路线都按表构造 action 并带 NEW_TASK`() {
        for (route in InstallPermissionNav.routesFor()) {
            val it = ApkUpdater.routeIntent(route, pkg)
            assertEquals(route.action, it.action)
            assertTrue(
                "route=${route.key} 必须带 FLAG_ACTIVITY_NEW_TASK",
                it.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0,
            )
            if (route.packageScoped) {
                assertEquals("route=${route.key} 必须带 package 数据", Uri.parse("package:$pkg"), it.data)
            } else {
                assertNull("route=${route.key} 不能带 package 数据（有的 TvSettings 只认无 data 的形态）", it.data)
            }
        }
    }

    @Test
    fun `最准的那条是带包名的安装未知应用页`() {
        val first = InstallPermissionNav.routesFor().first()
        val it = ApkUpdater.routeIntent(first, pkg)
        assertEquals("android.settings.MANAGE_UNKNOWN_APP_SOURCES", it.action)
        assertEquals(Uri.parse("package:$pkg"), it.data)
    }
}