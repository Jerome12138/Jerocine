package com.jerocine.tv.update

import android.app.Activity
import android.content.Intent
import android.net.Uri
import com.jerocine.player.update.ApkUpdater
import com.jerocine.shell.update.InstallPermissionNav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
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
    fun `安装器 Intent 必须带 mime 读授权 NEW_TASK 和 clipData（2026-12-27 主路径）`() {
        val uri = Uri.parse("content://art.jerocine.app.fileprovider/update_apk/Jerocine-1.2.0.apk")
        val it = ApkUpdater.installIntent(Intent.ACTION_VIEW, uri)
        assertEquals(Intent.ACTION_VIEW, it.action)
        assertEquals(uri, it.data)
        assertEquals("application/vnd.android.package-archive", it.type)
        assertTrue("要带读授权（否则安装器读不到 FileProvider 的包）", it.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue("要带 NEW_TASK", it.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertNotNull("clipData 里也要带 uri（部分 ROM 只认 clipData 的授权）", it.clipData)
        assertEquals(uri, it.clipData!!.getItemAt(0).uri)

        // 旧入口 ACTION_INSTALL_PACKAGE 同形（二级兜底）
        val legacy = ApkUpdater.installIntent(Intent.ACTION_INSTALL_PACKAGE, uri)
        assertEquals(Intent.ACTION_INSTALL_PACKAGE, legacy.action)
        assertEquals("application/vnd.android.package-archive", legacy.type)
        assertNotNull(legacy.clipData)
    }

    @Test
    fun `最准的那条是带包名的安装未知应用页`() {
        val first = InstallPermissionNav.routesFor().first()
        val it = ApkUpdater.routeIntent(first, pkg)
        assertEquals("android.settings.MANAGE_UNKNOWN_APP_SOURCES", it.action)
        assertEquals(Uri.parse("package:$pkg"), it.data)
    }

    @Test
    fun `resolveActivity 探活为空也不判死 仍照试 startActivity（2026-12-27 复审 ③）`() {
        val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val updater = ApkUpdater(activity)
        val first = InstallPermissionNav.routesFor().first()
        val firstIntent = ApkUpdater.routeIntent(first, activity.packageName)
        val probed = activity.packageManager.resolveActivity(firstIntent, 0)
        // Robolectric 里这些设置页没有注册 → 探活必然是 null（正是「假阴性」的那种情形）
        assertEquals("前提：本机探活为空（否则这条用例没测到假阴性分支）", null, probed)

        val result = updater.openInstallPermissionSettings()
        assertTrue("探活为空不能直接判死，应照试 startActivity 并成功", result.opened)
        val started = shadowOf(activity).nextStartedActivity
        assertEquals("真正发出的就是第一条路线", first.action, started?.action)
    }
}