package com.jerocine.shell.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 账号引导页文案（M6 Task 37 第一轮）。 */
class RegisterEntryTextTest {

    @Test
    fun `四种文案各自不同`() {
        val all = AccountGuideKind.values().map { RegisterEntryText.text(it) }
        assertEquals(4, all.size)
        assertTrue(all.map { it.title }.toSet().size == 4)
        assertTrue(RegisterEntryText.text(AccountGuideKind.FORGOT_PASSWORD).lineB.contains("忘记密码"))
        assertTrue(RegisterEntryText.text(AccountGuideKind.RESET_PASSWORD).lineB.contains("重置链接"))
        assertTrue(RegisterEntryText.text(AccountGuideKind.ACTIVATE).lineB.contains("激活链接"))
    }

    @Test
    fun `mode 与 smtpReady 决定入口形态`() {
        assertEquals(RegisterEntryMode.OPEN, RegisterEntryText.entryMode("open", true))
        assertEquals(RegisterEntryMode.SMTP_NOT_READY, RegisterEntryText.entryMode("open", false))
        assertEquals(RegisterEntryMode.DISABLED, RegisterEntryText.entryMode("off", true))
        // 申请制（apply）TV 端同样按未开放：表单在电视上无法完成
        assertEquals(RegisterEntryMode.DISABLED, RegisterEntryText.entryMode("apply", true))
        // mode 缺省按未开放处理：宁可没有入口，也不要点了报错的入口
        assertEquals(RegisterEntryMode.DISABLED, RegisterEntryText.entryMode(null, true))
    }

    @Test
    fun `未开放时入口行说明原因而不是留死链`() {
        assertEquals("注册功能已暂时下线，请联系管理员开通。", RegisterEntryText.entryLabel(RegisterEntryMode.DISABLED))
        assertEquals("需要注册或找回密码？", RegisterEntryText.entryLabel(RegisterEntryMode.OPEN))
    }

    @Test
    fun `注册页在不可用时降级文案`() {
        assertTrue(RegisterEntryText.registerText(RegisterEntryMode.SMTP_NOT_READY).lineB.contains("请稍后再试"))
        assertTrue(RegisterEntryText.registerText(RegisterEntryMode.DISABLED).lineB.contains("请联系管理员"))
        assertEquals("注册账号", RegisterEntryText.registerText(RegisterEntryMode.OPEN).title)
    }
}
