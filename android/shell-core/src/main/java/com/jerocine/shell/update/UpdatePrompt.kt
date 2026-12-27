package com.jerocine.shell.update

/**
 * 更新弹窗的**文案与可取消性**（2026-12-15）。
 *
 * 只做决定「弹什么、能不能取消」，不碰 Android：壳层拿 [Content] 去装配 JcDialog。
 *
 * ## 两种更新的差别（后台 `force` 字段决定）
 *
 * - **可选更新**（force=false）：可取消（返回键也能关），负向按钮是「忽略此版本」，
 *   点了就把该 versionCode 记进忽略名单 —— 同一个版本不再打扰，换了新版本会重新提示。
 * - **强制更新**（force=true）：**不可取消**，也没有负向按钮。
 *   忽略名单对它无效（[UpdateDecider] 里 force 判定排在忽略之前）。
 *
 * ## 装不上 / 设置页跳不过去时的兜底文案（2026-12-27）
 *
 * 点「立即更新」时系统还没给「安装未知应用」授权，会先弹 [installPermissionRequired]；
 * 用户点「去设置」后若所有系统设置页都打不开（雷鸟电视实报「没反应」），再弹 [settingsJumpFailed]。
 * 两个弹窗都遵守同一条线：**非强更给「忽略此版本」出口，强更不给** ——
 * 电视厂商可能把授权页整个裁掉，没有这个出口用户就卡死在「点了没反应」的循环里。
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
    /** 负向按钮（可选更新）：写清「这个版本不再提示」，与 [UpdateDecider] 的忽略口径一一对应。 */
    const val IGNORE_LABEL = "忽略此版本"
    private const val CONFIRM_LABEL = "立即更新"
    private const val GO_SETTINGS_LABEL = "去设置"
    private const val RETRY_LABEL = "再试一次"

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
            cancelLabel = if (force) null else IGNORE_LABEL,
            confirmLabel = CONFIRM_LABEL,
        )
    }

    /**
     * 「需要允许安装应用」弹窗（点「立即更新」但系统还未授权「安装未知应用」时）。
     *
     * 非强更可取消并给「忽略此版本」出口：TV 厂商可能根本打不开授权的设置页
     * （2026-12-27 雷鸟电视），不给出口用户就无限循环。
     */
    fun installPermissionRequired(appLabel: String, force: Boolean): Content {
        val message = "系统要求先允许「$appLabel」安装应用，才能完成更新。\n\n" +
            "请点「$GO_SETTINGS_LABEL」，在接下来的页面里打开该开关，然后返回本应用 —— " +
            "已授权的话会自动继续更新。"
        return Content(
            title = "需要允许安装应用",
            message = message,
            canCancel = !force,
            cancelLabel = if (force) null else IGNORE_LABEL,
            confirmLabel = GO_SETTINGS_LABEL,
        )
    }

    /**
     * 所有设置页兜底都打不开时的弹窗（把「没反应」变成能看懂、有下一步的提示）。
     *
     * @param attempted 已经尝试过的系统设置入口个数（具体哪几条失败记在 ApkUpdater 日志里）
     */
    fun settingsJumpFailed(appLabel: String, force: Boolean, attempted: Int): Content {
        val message = "没能自动打开系统设置（已尝试 $attempted 个入口）。\n\n" +
            "请手动打开电视设置 → 安全/限制（部分机型在「应用 → 应用管理」里）→ " +
            "允许安装未知应用 → 找到「$appLabel」并打开，然后返回本应用重新点「立即更新」。"
        return Content(
            title = "打不开系统设置",
            message = message,
            canCancel = !force,
            cancelLabel = if (force) null else IGNORE_LABEL,
            confirmLabel = RETRY_LABEL,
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