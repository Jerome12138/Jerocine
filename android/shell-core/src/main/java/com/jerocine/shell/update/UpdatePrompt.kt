package com.jerocine.shell.update

/**
 * 更新弹窗的**文案与可取消性**（2026-12-15）。
 *
 * 只做决定「弹什么、能不能取消」，不碰 Android：壳层拿 [Content] 去装配 JcDialog。
 *
 * ## 两种更新的差别（后台 `force` 字段决定）
 *
 * - **可选更新**（force=false）：可取消（返回键也能关），负向按钮是「暂不更新」，
 *   点了就把该 versionCode 记进忽略名单 —— 同一个版本不再打扰，换了新版本会重新提示。
 * - **强制更新**（force=true）：**不可取消**，也没有负向按钮。
 *   忽略名单对它无效（[UpdateDecider] 里 force 判定排在忽略之前）。
 *
 * ## 为什么正文要带版本号与安装包大小
 *
 * 遥控器上用户看不到「下载了多少」，所以在「立即更新」之前就告诉他这次要下多大 ——
 * 这是唯一能让"点下去会等多久"可预期的信息。
 */
object UpdatePrompt {

    /**
     * @param title 标题（含版本名/渠道）
     * @param message 正文（更新说明 + 体积提示）
     * @param canCancel 是否允许取消（返回键/点外部）
     * @param cancelLabel 负向按钮文案；null = 不显示负向按钮（强制更新）
     */
    data class Content(
        val title: String,
        val message: String,
        val canCancel: Boolean,
        val cancelLabel: String?,
        val confirmLabel: String,
    )

    private const val NO_CHANGELOG = "建议更新到最新版本以获得最佳体验"
    private const val CANCEL_LABEL = "暂不更新"
    private const val CONFIRM_LABEL = "立即更新"

    /**
     * @param latest 服务端下发的最新版本（调用方已确认 apkUrl 非空）
     * @param force 是否强制
     * @param apkSizeBytes 已知安装包体积；<=0 表示未知（不写进正文，不编造数字）
     */
    fun build(
        latest: AppVersion,
        force: Boolean,
        apkSizeBytes: Long = 0,
    ): Content {
        // 渠道只在 beta 时标出来：stable 是全量包，标了反而像特殊版本。
        val suffix = if (latest.channel == 1) "（beta）" else ""
        val title = "发现新版本 v${latest.versionName.ifBlank { latest.versionCode.toString() }}$suffix"

        val changelog = latest.changelog.trim()
        val body = changelog.ifBlank { NO_CHANGELOG }
        val sizeLine = if (apkSizeBytes > 0) "\n\n安装包 ${formatSize(apkSizeBytes)}" else ""
        // 强制更新要在正文里就讲清楚"这次不能跳过"，别让用户以为是普通提示
        val prefix = if (force) "本次更新为强制更新，需完成后才能继续使用。\n\n" else ""

        return Content(
            title = title,
            message = prefix + body + sizeLine,
            canCancel = !force,
            cancelLabel = if (force) null else CANCEL_LABEL,
            confirmLabel = CONFIRM_LABEL,
        )
    }

    /** 字节 → 人类可读（与下载进度共用同一套进位，避免两处数字对不上）。 */
    fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val kb = 1024.0
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024L * 1024L -> String.format("%.0f KB", bytes / kb)
            bytes < 1024L * 1024L * 1024L -> String.format("%.1f MB", bytes / (kb * kb))
            else -> String.format("%.2f GB", bytes / (kb * kb * kb))
        }
    }
}