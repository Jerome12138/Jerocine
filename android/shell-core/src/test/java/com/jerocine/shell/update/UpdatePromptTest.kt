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
 * 另外锁装不上时的兜底文案（2026-12-27 二版）：
 * - 强更**不写忽略名单**（没有「忽略此版本」），但**必须有出口**（保存安装包 / 知道了）——
 *   不能因为「强更不可忽略」把用户锁死在弹窗里；
 * - 保存兜底是**用户视角三步提示**，文案里不许出现 adb（普通人看不懂）。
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
    fun `设置返回仍未授权 给提示与下一步 强更不给忽略但有保存出口`() {
        val opt = UpdatePrompt.permissionStillBlocked("Jerocine", force = false)
        assertEquals("还没允许安装应用", opt.title)
        assertTrue(opt.message.contains("Jerocine"))
        assertTrue(opt.message.contains("去设置"))
        assertTrue("非强更必须能关掉（返回键也算忽略）", opt.canCancel)
        assertEquals("保存安装包", opt.cancelLabel)
        assertEquals("去设置", opt.confirmLabel)

        val forced = UpdatePrompt.permissionStillBlocked("Jerocine", force = true)
        assertFalse("强更不允许取消", forced.canCancel)
        assertEquals("强更也必须留出口：保存安装包", "保存安装包", forced.cancelLabel)
    }

    @Test
    fun `自动路径全失败只问要不要保存 不点就不做事`() {
        val opt = UpdatePrompt.saveFallbackOffer(force = false)
        assertEquals("要保存安装包吗？", opt.title)
        assertTrue("按钮要写明是保存安装包", opt.confirmLabel.contains("保存安装包"))
        assertTrue(opt.message.contains("下载/Jerocine"))
        assertTrue("要告诉用户「不点就什么都不发生」", opt.message.contains("不会保存"))
        assertFalse("普通人看不懂 adb，文案里不许出现", opt.message.contains("adb"))
        assertTrue(opt.canCancel)
        assertEquals("忽略此版本", opt.cancelLabel)

        val forced = UpdatePrompt.saveFallbackOffer(force = true)
        assertTrue("强更也要能关掉询问（不点就什么都不做）", forced.canCancel)
        assertEquals("知道了", forced.cancelLabel)
        assertEquals("强更也不给忽略按钮", "保存安装包", forced.confirmLabel)
    }

    @Test
    fun `保存成功 三步提示是用户视角 不提 adb 强更有知道了出口`() {
        val opt = UpdatePrompt.saveFallbackSaved(force = false)
        assertEquals("安装包已保存", opt.title)
        assertTrue("要告诉用户保存到哪", opt.message.contains("下载/Jerocine"))
        assertTrue("要让用户去文件管理找", opt.message.contains("文件管理"))
        assertTrue("要给找不到时的退路", opt.message.contains("存储"))
        assertFalse("普通人看不懂 adb，文案里不许出现", opt.message.contains("adb"))
        assertTrue(opt.canCancel)
        assertEquals("忽略此版本", opt.cancelLabel)
        assertEquals("尝试打开安装包", opt.confirmLabel)

        val forced = UpdatePrompt.saveFallbackSaved(force = true)
        assertTrue("强更也要能关掉弹窗（不然死锁）", forced.canCancel)
        assertEquals("知道了", forced.cancelLabel)
    }

    @Test
    fun `保存失败 原因原样写出 可重试`() {
        val c = UpdatePrompt.saveFallbackFailed("需要存储权限", force = false)
        assertEquals("保存安装包失败", c.title)
        assertTrue("失败原因必须给用户看（不静默）", c.message.contains("需要存储权限"))
        assertTrue(c.message.contains("下载/Jerocine"))
        assertEquals("重试保存", c.confirmLabel)
        assertEquals("忽略此版本", c.cancelLabel)
        assertEquals("知道了", UpdatePrompt.saveFallbackFailed("x", force = true).cancelLabel)
    }

    @Test
    fun `下载失败把原因摆出来 不静默`() {
        val c = UpdatePrompt.downloadFailed("下载失败：HTTP 404")
        assertEquals("更新下载失败", c.title)
        assertTrue(c.message.contains("下载失败：HTTP 404"))
        assertEquals("知道了", c.confirmLabel)
        assertTrue("只是提示，可取消（复审 ④）", c.canCancel)
        assertTrue(UpdatePrompt.downloadFailed("  ").message.contains("未知原因"))
    }

    @Test
    fun `安装包不在时 提示改成重新下载 不再说保存安装包`() {
        val opt = UpdatePrompt.permissionStillBlockedNoPackage("Jerocine", force = false)
        assertEquals("还没允许安装应用", opt.title)
        assertEquals("重新下载", opt.confirmLabel)
        assertEquals("忽略此版本", opt.cancelLabel)
        assertTrue(opt.canCancel)
        assertTrue(opt.message.contains("Jerocine"))
        assertTrue("要说明安装包已不在", opt.message.contains("安装包已经不在了"))
        assertFalse("不能再出现「保存安装包」按钮文案", opt.message.contains("保存安装包"))

        val forced = UpdatePrompt.permissionStillBlockedNoPackage("Jerocine", force = true)
        assertFalse("强更不可忽略", forced.canCancel)
        assertEquals("知道了", forced.cancelLabel)
    }

    /**
     * 2026-12-29：拉起过安装器、回到 App 却发现没装上（坚果投影仪厂商安装器失败）——
     * 不能再静默结束，要给「重新安装（用缓存包，不重新下）/ 保存安装包」两个出口。
     */
    @Test
    fun `安装未完成 给重新安装与保存安装包 不静默`() {
        val opt = UpdatePrompt.installFailed("Jerocine", force = false)
        assertEquals("安装未完成", opt.title)
        assertTrue(opt.message.contains("Jerocine"))
        assertTrue("主按钮要写明是重新安装", opt.confirmLabel.contains("重新安装"))
        assertTrue("要说清不会重新下载", opt.message.contains("不会重新下载"))
        assertTrue("要有保存兜底", opt.message.contains("下载/Jerocine"))
        assertEquals("保存安装包", opt.cancelLabel)
        assertTrue(opt.canCancel)
        assertFalse("普通人看不懂 adb，文案里不许出现", opt.message.contains("adb"))

        val forced = UpdatePrompt.installFailed("Jerocine", force = true)
        assertFalse("强更不允许取消", forced.canCancel)
        assertEquals("强更也要有出口：保存安装包", "保存安装包", forced.cancelLabel)
        assertEquals("重新安装", forced.confirmLabel)
    }

    @Test
    fun `安装未完成且缓存包不在 主按钮改重新下载`() {
        val opt = UpdatePrompt.installFailedNoPackage("Jerocine", force = false)
        assertEquals("安装未完成", opt.title)
        assertEquals("重新下载", opt.confirmLabel)
        assertEquals("忽略此版本", opt.cancelLabel)
        assertTrue(opt.message.contains("安装包已经不在了"))
        assertFalse("没包可存，不能再出现保存安装包", opt.message.contains("保存安装包"))

        val forced = UpdatePrompt.installFailedNoPackage("Jerocine", force = true)
        assertFalse(forced.canCancel)
        assertEquals("知道了", forced.cancelLabel)
    }

    /**
     * 2026-12-29 用户：下载后 md5 校验不符 → 异常提示（跟网络失败区分开，写明已删除、期望/实际）。
     */
    @Test
    fun `安装包 md5 校验失败 单独提示 写明已删除与期望实际`() {
        val c = UpdatePrompt.checksumFailed("098F6BCD4621D373CADE4E832627B4F6", "00000000000000000000000000000000")
        assertEquals("安装包校验失败", c.title)
        assertTrue(c.message.contains("MD5"))
        assertTrue("要说明已删除这份包", c.message.contains("已删除"))
        assertTrue("期望值转小写摆出来", c.message.contains("098f6bcd4621d373cade4e832627b4f6"))
        assertTrue(c.message.contains("00000000000000000000000000000000"))
        assertTrue("不是网络失败：不提「检查网络」", !c.message.contains("检查网络"))
        assertEquals("知道了", c.confirmLabel)
        assertTrue(c.canCancel)

        // 空值不摆「（期望 —，实际 —）」这类没信息量的括号
        val blank = UpdatePrompt.checksumFailed("", "")
        assertFalse(blank.message.contains("期望"))
    }
}
