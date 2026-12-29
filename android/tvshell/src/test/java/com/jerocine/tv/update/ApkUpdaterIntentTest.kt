package com.jerocine.tv.update

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Build
import com.jerocine.player.update.ApkUpdater
import com.jerocine.shell.update.InstallPermissionNav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.io.File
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

    /**
     * 2026-12-29（坚果投影仪 Android 6 实测）：content:// 会走厂商安装器的 InstallStaging，
     * 它把包拷进私有目录后 defcontainer 读不了 → INSTALL_FAILED_INVALID_APK。
     * API<24 改用 file:// 直连 PackageInstallerActivity（绕过 staging）。
     */
    @Test
    fun `API 小于 24 用 file URI，24 及以上仍用 content`() {
        assertTrue(ApkUpdater.useFileUriForInstaller(21))
        assertTrue(ApkUpdater.useFileUriForInstaller(23))
        assertFalse("API 24+ 用 file:// 会抛 FileUriExposedException", ApkUpdater.useFileUriForInstaller(24))
        assertFalse(ApkUpdater.useFileUriForInstaller(34))
    }

    /** 覆写成「API<24 分支」的替身（离线测试环境没有 Android 6 的 Robolectric jar）。 */
    private class FileUriUpdater(activity: Activity) : ApkUpdater(activity) {
        override fun useFileUriForInstaller(): Boolean = true
    }

    @Test
    fun `API 小于 24 分支用 file URI 拉起安装器（坚果上才装得上）`() {
        val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val updater = FileUriUpdater(activity)
        val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
        val apk = File(dir, "Jerocine-1.2.0.apk").apply { writeText("x") }

        val r = updater.install(apk)
        assertTrue("应拉起安装器", r.started)
        val it = shadowOf(activity).nextStartedActivity
        assertEquals("API<24 必须是 file://（绕过厂商 InstallStaging）", "file", it.data!!.scheme)
        assertEquals(Uri.fromFile(apk), it.data)
        assertEquals("application/vnd.android.package-archive", it.type)
        assertTrue(it.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    /** verifySameSigner 真读签名（假文件在 Robolectric 里过不了）→ 覆写成 true，只测其余判定。 */
    private class SignerOkUpdater(activity: Activity) : ApkUpdater(activity) {
        override fun verifySameSigner(apk: File): Boolean = true
    }

    @Test
    fun `cachedApk 只认同版本同包名且签名一致的缓存包`() {
        val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val updater = SignerOkUpdater(activity)
        val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
        val apk = File(dir, "Jerocine-1.2.0.apk").apply { writeText("x") }
        val info = PackageInfo().apply {
            packageName = activity.packageName
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode = 1234 else versionCode = 1234
        }
        shadowOf(activity.packageManager).setPackageArchiveInfo(apk.absolutePath, info)

        assertNotNull("版本/包名/签名都对 → 复用", updater.cachedApk("1.2.0", 1234, ""))
        assertNull("versionCode 不一致（同名不同构建号）→ 不复用", updater.cachedApk("1.2.0", 1235, ""))
        assertNull("没有缓存文件 → 不复用", updater.cachedApk("1.3.0", 1234, ""))

        // 2026-12-29 用户：复用已下载的包要看 md5 —— 接口下发了 md5 就必须一致
        val good = ApkUpdater.fileMd5Hex(apk)
        assertNotNull("md5 一致 → 复用", updater.cachedApk("1.2.0", 1234, good))
        assertNotNull("md5 大小写不敏感", updater.cachedApk("1.2.0", 1234, good!!.uppercase()))
        assertNull("md5 对不上（文件被换过/下载不完整）→ 不复用", updater.cachedApk("1.2.0", 1234, "0".repeat(32)))
        assertNull("md5 为空串以外写错（不是 32 位）→ 也不复用", updater.cachedApk("1.2.0", 1234, "abc"))
    }

    @Test
    fun `fileMd5Hex 输出小写 32 位且与已知 md5 一致`() {
        val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val f = File(activity.cacheDir, "abc.txt").apply { writeText("abc") }
        // md5("abc") = 900150983cd24fb0d6963f7d28e17f72
        assertEquals("900150983cd24fb0d6963f7d28e17f72", ApkUpdater.fileMd5Hex(f))
        assertEquals(32, ApkUpdater.fileMd5Hex(f)!!.length)
    }

    /**
     * 2026-12-29 用户：下载后也要校验 md5（md5Matches 是「缓存复用」与「下载后校验」共用的唯一口径）。
     */
    @Test
    fun `md5Matches 空期望不校验 大小写不敏感 不符即不过`() {
        val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val f = File(activity.cacheDir, "md5-check.txt").apply { writeText("abc") }
        val good = "900150983cd24fb0d6963f7d28e17f72"

        assertTrue("期望为空（老服务端/老记录）→ 不校验", ApkUpdater.md5Matches(f, null))
        assertTrue("期望为空串 → 不校验", ApkUpdater.md5Matches(f, "  "))
        assertTrue("一致 → 通过", ApkUpdater.md5Matches(f, good))
        assertTrue("大写也认（大小写不敏感）", ApkUpdater.md5Matches(f, good.uppercase()))
        assertFalse("不一致 → 不通过", ApkUpdater.md5Matches(f, "0".repeat(32)))
        assertFalse("读不到文件 → 不通过", ApkUpdater.md5Matches(File(activity.cacheDir, "nope.bin"), good))
    }
}
