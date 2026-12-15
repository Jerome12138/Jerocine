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
 * 2. 可选更新可取消，负向按钮是「暂不更新」；
 * 3. 没有更新说明时不编造内容，走固定兜底句；体积未知时不给数字。
 */
class UpdatePromptTest {

    private fun v(
        name: String = "1.2.0",
        code: Long = 1200,
        changelog: String = "",
        channel: Int = 0,
    ) = AppVersion(versionCode = code, versionName = name, apkUrl = "https://x/a.apk", changelog = changelog, channel = channel)

    @Test
    fun `可选更新 可取消且有暂不更新`() {
        val c = UpdatePrompt.build(v(changelog = "- 修了若干问题"), force = false)
        assertEquals("发现新版本 v1.2.0", c.title)
        assertEquals("- 修了若干问题", c.message)
        assertTrue("可选更新必须能取消", c.canCancel)
        assertEquals("暂不更新", c.cancelLabel)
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
}