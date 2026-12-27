package com.jerocine.shell.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 更新弹窗文案与可取消性（2026-12-15）。
 *
 * 锁三件事：
 * 1. 强制更新**不可取消、没有负向按钮**（否则用户一点返回就绕过了强制）；
 * 2. 可选更新可取消，负向按钮是「忽略此版本」；
 * 3. 没有更新说明时不编造内容，走固定兜底句；体积未知时不给数字。
 *
 * 另外锁「去设置」两段兑底文案（2026-12-27）：非强更两级弹窗都给「忽略此版本」出口，
 * 强更一律不给（否则强更就被绕过去了）。
 */
class UpdatePromptTest {

    private fun v(
        name: String = "1.2.0",
        code: Long = 1200,
        changelog: String = "",
        channel: Int = 0,
    ) = AppVersion(versionCode = code, versionName = name, apkUrl = "https://x/a.apk", changelog = changelog, channel = channel)

    @Test
    fun `可选更新 可取消且有忽略此版本`() {
        val c = UpdatePrompt.build(v(changelog = "- 修了若干问题"), force = false)
        assertEquals("发现新版本 v1.2.0", c.title)
        assertEquals("- 修了若干问题", c.message)
        assertTrue("可选更新必须能取消", c.canCancel)
        assertEquals("忽略此版本", c.cancelLabel)
        assertEquals("立即更新", c.confirmLabel)
    }

    @Test
    fun `强制更新 不可取消且无负向按钮`() {
        val c = UpdatePrompt.build(v(), force = true)
        assertFalse("强制更新不能取消", c.canCancel)
        assertNull("强制更新不给负向按钮", c.cancelLabel)
        assertTrue("正文要讲清楚强制", c.message.startsWith("本次更新为强制更新"))
    }

    @Test
    fun `没有更新说明时用固定兜底句 不编造内容`() {
        val c = UpdatePrompt.build(v(changelog = "   "), force = false)
        assertEquals("建议更新到最新版本以获得最佳体验", c.message)
    }

    @Test
    fun `版本名为空时标题退回版本号`() {
        val c = UpdatePrompt.build(v(name = "", code = 1201), force = false)
        assertEquals("发现新版本 v1201", c.title)
    }

    @Test
    fun `beta 渠道在标题里标出来 stable 不标`() {
        assertEquals("发现新版本 v1.2.0（beta）", UpdatePrompt.build(v(channel = 1), false).title)
        assertEquals("发现新版本 v1.2.0", UpdatePrompt.build(v(channel = 0), false).title)
    }

    @Test
    fun `已知体积写进正文 未知体积不写`() {
        val withSize = UpdatePrompt.build(v(), force = false, apkSizeBytes = 24L * 1024 * 1024)
        assertTrue(withSize.message.contains("安装包 24.0 MB"))
        val unknown = UpdatePrompt.build(v(), force = false, apkSizeBytes = 0)
        assertFalse("体积未知时不能编数字", unknown.message.contains("安装包"))
    }

    @Test
    fun `体积进位`() {
        assertEquals("0 B", UpdatePrompt.formatSize(0))
        assertEquals("512 B", UpdatePrompt.formatSize(512))
        assertEquals("1 KB", UpdatePrompt.formatSize(1024))
        assertEquals("1.5 MB", UpdatePrompt.formatSize((1.5 * 1024 * 1024).toLong()))
        assertEquals("2.00 GB", UpdatePrompt.formatSize(2L * 1024 * 1024 * 1024))
    }

    @Test
    fun `需要允许安装应用 可选更新给忽略出口 强更不给`() {
        val opt = UpdatePrompt.installPermissionRequired("Jerocine", force = false)
        assertEquals("需要允许安装应用", opt.title)
        assertTrue(opt.message.contains("Jerocine"))
        assertTrue(opt.message.contains("去设置"))
        assertTrue(opt.canCancel)
        assertEquals("忽略此版本", opt.cancelLabel)
        assertEquals("去设置", opt.confirmLabel)

        val forced = UpdatePrompt.installPermissionRequired("Jerocine", force = true)
        assertFalse("强更不允许取消", forced.canCancel)
        assertNull("强更不给忽略按钮", forced.cancelLabel)
    }

    @Test
    fun `设置页全打不开 可选更新给忽略出口 强更不给 且写明尝试次数`() {
        val opt = UpdatePrompt.settingsJumpFailed("Jerocine", force = false, attempted = 6)
        assertEquals("打不开系统设置", opt.title)
        assertTrue("要告诉用户试了几条", opt.message.contains("已尝试 6 个入口"))
        assertTrue("要给手动路径", opt.message.contains("允许安装未知应用"))
        assertTrue(opt.canCancel)
        assertEquals("忽略此版本", opt.cancelLabel)
        assertEquals("再试一次", opt.confirmLabel)

        val forced = UpdatePrompt.settingsJumpFailed("Jerocine", force = true, attempted = 6)
        assertFalse(forced.canCancel)
        assertNull(forced.cancelLabel)
        assertEquals("再试一次", forced.confirmLabel)
    }
}