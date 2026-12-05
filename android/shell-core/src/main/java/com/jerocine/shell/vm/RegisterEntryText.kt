package com.jerocine.shell.vm

/**
 * 账号引导页的文案选择（M6 Task 37）。纯逻辑，不发请求、不做注册/激活/重置。
 *
 * 四种引导（注册 / 激活 / 找回密码 / 重置密码）是**同一页面的四组文案**，
 * 逐字对齐 web TV 版（`RegisterTv.vue` / `ActivateTv.vue` / `ForgotPasswordTv.vue` / `ResetPasswordTv.vue`）。
 */
enum class AccountGuideKind { REGISTER, ACTIVATE, FORGOT_PASSWORD, RESET_PASSWORD }

/** 注册入口文案的三种形态（未开放 / smtp 未就绪 / 正常） */
enum class RegisterEntryMode { OPEN, SMTP_NOT_READY, DISABLED }

data class GuideText(val title: String, val lineA: String, val lineB: String)

object RegisterEntryText {

    private const val DISABLED_LINE = "注册功能已暂时下线，请联系管理员开通。"

    /**
     * `GET /auth/register-config` → 入口形态。服务端 mode 取值为 `off` / `open` / `apply`
     * （`web/src/types/user.ts:82`）：
     * - `open` + smtpReady → 可注册
     * - `open` 但 smtp 未就绪 → 降到「暂不支持」
     * - `apply`（申请制）与 `off`、缺省 → 一律按「未开放」，因为 TV 无法完成申请表单
     */
    fun entryMode(mode: String?, smtpReady: Boolean): RegisterEntryMode = when {
        mode != "open" -> RegisterEntryMode.DISABLED
        !smtpReady -> RegisterEntryMode.SMTP_NOT_READY
        else -> RegisterEntryMode.OPEN
    }

    /** 登录页「需要注册或找回密码？」这行的文案：未开放时直接说明原因，不留可点但无效的入口 */
    fun entryLabel(mode: RegisterEntryMode): String = when (mode) {
        RegisterEntryMode.OPEN -> "需要注册或找回密码？"
        RegisterEntryMode.SMTP_NOT_READY -> "需要注册或找回密码？"
        RegisterEntryMode.DISABLED -> DISABLED_LINE
    }

    /** 四种引导页文案（逐字对齐 web TV 版） */
    fun text(kind: AccountGuideKind): GuideText = when (kind) {
        AccountGuideKind.REGISTER -> GuideText(
            title = "注册账号",
            lineA = "电视端不便输入邮箱与验证码。",
            lineB = "请在电脑或手机上访问本站完成注册，之后可用扫码或账号密码登录。",
        )
        AccountGuideKind.ACTIVATE -> GuideText(
            title = "激活账号",
            lineA = "电视端不便设置密码。",
            lineB = "请在电脑或手机上打开邮件中的激活链接，完成设置后即可回来登录。",
        )
        AccountGuideKind.FORGOT_PASSWORD -> GuideText(
            title = "找回密码",
            lineA = "电视端不便输入邮箱。",
            lineB = "请在电脑或手机上访问本站，通过「忘记密码」邮件链接重置。",
        )
        AccountGuideKind.RESET_PASSWORD -> GuideText(
            title = "重置密码",
            lineA = "电视端不便设置密码。",
            lineB = "请在电脑或手机上打开邮件中的重置链接，完成设置后即可回来登录。",
        )
    }

    /** 注册页在 smtp 未就绪 / 未开放时的降级文案（与 web `smtpReady ? ... : ...` 同分支） */
    fun registerText(mode: RegisterEntryMode): GuideText = when (mode) {
        RegisterEntryMode.OPEN -> text(AccountGuideKind.REGISTER)
        RegisterEntryMode.SMTP_NOT_READY -> GuideText(
            title = "注册账号",
            lineA = "暂不支持注册。",
            lineB = "本站当前未开放注册，请稍后再试。",
        )
        RegisterEntryMode.DISABLED -> GuideText(
            title = "注册账号",
            lineA = "暂不支持注册。",
            lineB = DISABLED_LINE,
        )
    }
}
