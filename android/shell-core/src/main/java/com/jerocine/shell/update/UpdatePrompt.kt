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
 * ## 装不上时的兜底文案（2026-12-27 重排，顺应用户「先直接拉安装器」的口径）
 *
 * 主路径是「下载完直接拉系统安装器」，不再拿「安装未知应用」授权当闸门。
 * 自动路径都走不通时：
 * - [permissionStillBlocked]：用户去设置返回了、系统仍不允许安装 → 再给提示与下一步（不静默结束）；
 * - [saveFallbackOffer]：**自动路径全失败后只问一句、不自动保存**（2026-12-27 用户：
 *   「安装保存保底的操作，让有需要的用户主动点击下载，不要自动下载」）——
 *   用户点了「保存安装包」才真去复制文件，不点关掉就什么都不发生（不耗流量、不占空间）；
 * - [saveFallbackSaved]：点了并保存成功 → 用户视角三步提示（不提 adb 之类普通人看不懂的东西）
 *   +「尝试打开安装包」；
 * - [saveFallbackFailed]：保存失败要把原因说出来（不静默）。
 *
 * 同一条线：**强更不写忽略名单**，但**强更也必须有出口**（保存安装包 / 知道了）——
 * 不能因为「强更不可忽略」就把用户锁死在「点了没反应」的循环里。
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
    private const val SAVE_INSTALLER_LABEL = "保存安装包"
    private const val OPEN_SAVED_LABEL = "尝试打开安装包"
    private const val RETRY_SAVE_LABEL = "重试保存"
    private const val KNOW_LABEL = "知道了"
    private const val REDOWNLOAD_LABEL = "重新下载"
    private const val REINSTALL_LABEL = "重新安装"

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
     * 用户从系统设置回来了、可系统仍不允许安装（[UpdateDecider] 之外的运行时事实）：
     * 再给一次提示与下一步，**不静默结束**（静默 = 用户眼里的「点了没反应」）。
     *
     * 负向按钮是「保存安装包」而不是忽略：自动装不上的时候，把包存到用户找得到的地方
     * 让人自己点开装，正是用户点名要的兜底（2026-12-27）。强更不给忽略，但**必须留出口**。
     */
    fun permissionStillBlocked(appLabel: String, force: Boolean): Content {
        val message = "返回后系统仍不允许「$appLabel」安装应用。\n\n" +
            "可以再点「$GO_SETTINGS_LABEL」试一次：设置 → 安全/限制，或「应用 → 应用管理」→ 本应用 → 允许安装未知应用。\n\n" +
            "也可以点「$SAVE_INSTALLER_LABEL」，把安装包存到「${UpdateSaveFallback.USER_LABEL}」，自己用「文件管理」点开安装。"
        return Content(
            title = "还没允许安装应用",
            message = message,
            canCancel = !force,
            cancelLabel = SAVE_INSTALLER_LABEL,
            confirmLabel = GO_SETTINGS_LABEL,
        )
    }

    /**
     * 同 [permissionStillBlocked]，但**安装包已经不在了**（缓存被系统清掉）：
     * 这时「去设置 / 保存安装包」两个按钮只能干「重新下载」一件事，文案必须说清
     * （2026-12-27 复审 ①）——主按钮「重新下载」，副按钮「忽略此版本 / 知道了」。
     */
    fun permissionStillBlockedNoPackage(appLabel: String, force: Boolean): Content {
        val message = "返回后系统仍不允许「$appLabel」安装应用。\n\n" +
            "上次下载的安装包已经不在了（系统清理了缓存）。可以点「$REDOWNLOAD_LABEL」重新下载，下完会再试一次安装。"
        return Content(
            title = "还没允许安装应用",
            message = message,
            canCancel = !force,
            cancelLabel = if (force) KNOW_LABEL else IGNORE_LABEL,
            confirmLabel = REDOWNLOAD_LABEL,
        )
    }

    /**
     * 拉起过系统安装器、回到 App 却发现没装上（2026-12-29，坚果投影仪实测：厂商安装器的
     * `InstallStaging` 把包拷进私有目录后 defcontainer 读不了 → INSTALL_FAILED_INVALID_APK）。
     *
     * 以前这种情形回到 App 什么都不弹 —— 用户只看到「安装失败」却不知道下一步。
     * 主按钮「重新安装」：**复用已下载的缓存包**，不重新下载；副按钮「保存安装包」：
     * 存到「下载/Jerocine」用文件管理点开装（这条在坚果上实测能装上）。
     */
    fun installFailed(appLabel: String, force: Boolean): Content {
        val dir = UpdateSaveFallback.USER_LABEL
        val message = "系统安装器已经打开，但「$appLabel」没有装上。\n\n" +
            "可以点「$REINSTALL_LABEL」再试一次（用的是已经下载好的安装包，不会重新下载）。\n\n" +
            "如果还是装不上，可以点「$SAVE_INSTALLER_LABEL」，把安装包存到「$dir」，之后用「文件管理」找到它点开安装。"
        return Content(
            title = "安装未完成",
            message = message,
            canCancel = !force,
            cancelLabel = SAVE_INSTALLER_LABEL,
            confirmLabel = REINSTALL_LABEL,
        )
    }

    /**
     * 同 [installFailed]，但**缓存包已经不在了**（被系统清掉）：主按钮改「重新下载」，
     * 不再出现「保存安装包」（没包可存）。
     */
    fun installFailedNoPackage(appLabel: String, force: Boolean): Content {
        val message = "系统安装器已经打开，但「$appLabel」没有装上。\n\n" +
            "上次下载的安装包已经不在了（系统清理了缓存）。可以点「$REDOWNLOAD_LABEL」重新下载，下完会再试一次安装。"
        return Content(
            title = "安装未完成",
            message = message,
            canCancel = !force,
            cancelLabel = if (force) KNOW_LABEL else IGNORE_LABEL,
            confirmLabel = REDOWNLOAD_LABEL,
        )
    }

    /**
     * 自动路径全失败后「问一句」的弹窗（2026-12-27 用户要求：**不许自动保存/下载**）。
     *
     * 只摆一个明确按钮「保存安装包」——用户点了才把已下载的缓存包复制到公共「下载/Jerocine」；
     * 不点就关掉（返回键也算）什么都不发生：不下载、不写公共目录、不耗流量。
     *
     * @param force 强更：取消键是「知道了」（只关窗、不写忽略）；非强更：取消键是「忽略此版本」。
     */
    fun saveFallbackOffer(force: Boolean): Content {
        val dir = UpdateSaveFallback.USER_LABEL
        val message = "自动安装没有成功（系统安装器打不开，系统设置也进不去）。\n\n" +
            "如果有需要，可以点「$SAVE_INSTALLER_LABEL」，把安装包保存到「$dir」，之后用「文件管理」找到它点开安装。\n\n" +
            "不需要的话直接关掉就行 —— 不会保存，也不会占用空间。"
        return Content(
            title = "要保存安装包吗？",
            message = message,
            canCancel = true,
            cancelLabel = if (force) KNOW_LABEL else IGNORE_LABEL,
            confirmLabel = SAVE_INSTALLER_LABEL,
        )
    }

    /**
     * 安装包已保存到公共「下载/Jerocine」的三步提示（用户视角，**不写 adb 命令** —— 普通人看不懂）。
     *
     * 强更也有出口：「知道了」只关掉弹窗、**不写忽略名单**（下次启动仍会提示强更），
     * 而不是像「忽略此版本」那样把强更绕过去。
     */
    fun saveFallbackSaved(force: Boolean): Content {
        val dir = UpdateSaveFallback.USER_LABEL
        val message = "自动安装没有成功，安装包已保存到「$dir」。\n\n" +
            "① 打开电视上的「文件管理」，进入「$dir」找到安装包，点它安装；\n" +
            "② 若找不到，可在「应用设置 → 存储」里的下载目录看到。\n\n" +
            "也可以点「$OPEN_SAVED_LABEL」直接再试一次。"
        return Content(
            title = "安装包已保存",
            message = message,
            canCancel = true,
            cancelLabel = if (force) KNOW_LABEL else IGNORE_LABEL,
            confirmLabel = OPEN_SAVED_LABEL,
        )
    }

    /**
     * 保存到公共下载目录失败：把原因原样告给用户（不静默吞掉）。
     *
     * @param reason 已本地化的原因（如「需要存储权限」「MediaStore 插入失败」）
     */
    fun saveFallbackFailed(reason: String, force: Boolean): Content {
        val message = "自动安装没有成功，本想把安装包保存到「${UpdateSaveFallback.USER_LABEL}」供您手动安装，但保存没有成功：\n\n" +
            "$reason\n\n" +
            "可以点「$RETRY_SAVE_LABEL」再试一次。"
        return Content(
            title = "保存安装包失败",
            message = message,
            canCancel = true,
            cancelLabel = if (force) KNOW_LABEL else IGNORE_LABEL,
            confirmLabel = RETRY_SAVE_LABEL,
        )
    }

    /**
     * 更新包下载失败 / 中断（网络断、HTTP 错、签名校验不过）：把原因摆出来，不静默。
     *
     * @param message 已本地化的原因（来自 ApkUpdater 的 onFailure）
     */
    fun downloadFailed(message: String): Content {
        val why = message.trim().ifBlank { "未知原因" }
        return Content(
            title = "更新下载失败",
            message = "$why\n\n请检查网络后，稍后在设置里再点「检查更新」重试。",
            canCancel = true, // 只是提示，不拦路（2026-12-27 复审 ④）
            cancelLabel = null,
            confirmLabel = "知道了",
        )
    }

    /**
     * 安装包校验失败（MD5 与服务器下发的不一致，2026-12-29）。
     *
     * 下载完成后的异常：文件已删除、不能拿去装。文案要跟网络失败区分开 ——
     * 这不是网络问题，重新下载通常就好；不写技术参数，但告知已删除。
     */
    fun checksumFailed(expected: String, actual: String): Content {
        val exp = expected.trim().lowercase()
        val act = actual.trim().lowercase()
        val detail = if (exp.isNotEmpty() || act.isNotEmpty()) {
            "\n\n（期望 ${exp.ifEmpty { "—" }}，实际 ${act.ifEmpty { "—" }}）"
        } else {
            ""
        }
        return Content(
            title = "安装包校验失败",
            message = "下载的安装包与服务器上的不一致（MD5 校验未通过），可能下载不完整。" +
                "\n\n已删除这份安装包，请重新点「检查更新」再试。" + detail,
            canCancel = true,
            cancelLabel = null,
            confirmLabel = "知道了",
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