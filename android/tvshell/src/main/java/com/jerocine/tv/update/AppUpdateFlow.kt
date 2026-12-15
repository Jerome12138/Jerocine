package com.jerocine.tv.update

import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.jerocine.player.data.ServerUrl
import com.jerocine.player.ui.GlassToast
import com.jerocine.player.ui.JcDialog
import com.jerocine.player.ui.JcUi
import com.jerocine.player.update.ApkUpdater
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.platform.SharedPrefsStore
import com.jerocine.shell.settings.ShellPrefs
import com.jerocine.shell.update.AppVersion
import com.jerocine.shell.update.DownloadProgress
import com.jerocine.shell.update.UpdateDecider
import com.jerocine.shell.update.UpdatePrefs
import com.jerocine.shell.update.UpdatePrompt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * APK 自升级的壳层编排（2026-12-15）。
 *
 * 三段职责分开：判定在 `UpdateDecider`（纯函数），文案在 `UpdatePrompt`（纯函数），
 * 下载与安装 [ApkUpdater]（Android），这里只负责**把它们串成一次用户可感知的流程**。
 *
 * ## 触发点与优先级（用户明确要求）
 *
 * 冷启动时**先查版本**，有更新就先弹更新弹窗，**不弹「继续观看」**——
 * 后者在更新流程结束（关闭弹窗/开始下载）后才考虑。由 [checkAtStartup] 的
 * `onDone` 回调串起：更新弹窗一出现就算"已处理过"，不再让续播弹窗压在上面。
 *
 * ## 强制 vs 可选（服务端 `force` 决定）
 *
 * - 强制：弹窗不可取消、无负向按钮；点「立即更新」进下载。
 * - 可选：可取消，点「暂不更新」把该 versionCode 写进忽略名单，同版本不再打扰。
 *
 * ## 为什么下载期间要自己画进度
 *
 * 投影仪上一个几十 MB 的包可能下几分钟。只给一条 toast「开始下载」的话，
 * 用户完全不知道还要等多久、也分不清"卡住了"和"在下"。所以下载走一个**不可取消**的
 * 进度弹窗（下载本身可被返回键终止？不 —— 中途终止会留下 to 半个包，见 [ApkUpdater]），
 * 失败时把原因直接写在同一个弹窗里。
 */
class AppUpdateFlow(private val activity: Activity) {

    private val updater = ApkUpdater(activity)
    private val prefs by lazy {
        UpdatePrefs(SharedPrefsStore.plain(activity, ShellPrefs.NAME))
    }

    /** 当前已安装的 versionCode（读 PackageManager，不依赖 BuildConfig —— 库模块拿不到） */
    fun currentVersionCode(): Long {
        return try {
            @Suppress("DEPRECATION")
            val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
        } catch (e: PackageManager.NameNotFoundException) {
            0L
        }
    }

    private fun currentVersionName(): String = try {
        activity.packageManager.getPackageInfo(activity.packageName, 0).versionName.orEmpty()
    } catch (e: PackageManager.NameNotFoundException) {
        ""
    }

    /**
     * 冷启动检查。
     *
     * @param onDone 无论有没有更新都会调用一次（壳层据此决定是否继续弹「继续观看」）。
     *        超时也调 —— 网络挂了不能把续播提示一起拖没了。
     */
    fun checkAtStartup(lifecycleOwner: LifecycleOwner, onDone: () -> Unit) {
        lifecycleOwner.lifecycleScope.launch {
            val latest = withTimeoutOrNull(STARTUP_TIMEOUT_MS) {
                runCatching { ServiceLocator.repository.latestVersion() }.getOrNull()
            }
            val handled = showIfAvailable(latest, manual = false)
            if (!handled) onDone()
        }
    }

    /** 设置抽屉里的「检查更新」：手动触发，即使没更新也给明确反馈，且忽略名单不生效。 */
    fun checkManually(lifecycleOwner: LifecycleOwner) {
        lifecycleOwner.lifecycleScope.launch {
            val latest = runCatching { ServiceLocator.repository.latestVersion() }.getOrNull()
            if (latest == null) {
                GlassToast.show(activity, "检查更新失败：网络异常")
                return@launch
            }
            if (!showIfAvailable(latest, manual = true)) {
                val now = currentVersionName().ifBlank { currentVersionCode().toString() }
                JcDialog.message(activity)
                    .title("检查更新")
                    .message("已是最新版 v$now")
                    .confirmButton("知道了")
                    .show()
            }
        }
    }

    /**
     * @return true = 已经弹了更新弹窗（调用方不要再弹别的提示）
     */
    private fun showIfAvailable(latest: AppVersion?, manual: Boolean): Boolean {
        val decision = UpdateDecider.decide(
            currentVersionCode = currentVersionCode(),
            latest = latest,
            ignoredVersionCode = prefs.ignoredVersionCode(),
            manual = manual,
        )
        if (!decision.available || latest == null) return false

        val content = UpdatePrompt.build(latest, decision.force)
        val dialog = JcDialog.message(activity)
            .title(content.title)
            .message(content.message)
            .cancelable(content.canCancel)
            .confirmButton(content.confirmLabel) { startDownload(latest) }
        if (content.cancelLabel != null) {
            dialog.cancelButton(content.cancelLabel) { ignore(latest.versionCode) }
        }
        val shown = dialog.show()
        // 可选更新按**返回键**关闭：语义与「暂不更新」相同。
        // 不记忽略的话，用户每开一次应用就被问一次 —— 那不是"可选"，是骚扰。
        // 强制更新 cancelable=false，走不到这里（保险起见再判一次 canCancel）。
        if (content.canCancel) {
            shown.setOnDismissListener {
                if (latest.versionCode > prefs.ignoredVersionCode()) ignore(latest.versionCode)
            }
        }
        return true
    }

    /** 记为「暂不更新」的版本：同版本不再提示；服务端发更高版本会重新提示（force 不受影响） */
    private fun ignore(versionCode: Long) = prefs.setIgnoredVersionCode(versionCode)

    private fun startDownload(latest: AppVersion) {
        if (!updater.canInstallPackages()) {
            // API 26+ 必须由用户按应用授权，否则调安装器会被系统静默拦掉（表现为"点了没反应"）
            JcDialog.message(activity)
                .title("需要允许安装应用")
                .message(
                    "系统要求先允许「${appLabel()}」安装应用，才能完成更新。\n\n" +
                        "请在接下来的页面里打开该开关，然后回到应用重新点「检查更新」。",
                )
                .cancelable(false)
                .confirmButton("去设置") { updater.openInstallPermissionSettings() }
                .show()
            return
        }
        val progressDialog = buildProgressDialog()
        progressDialog.show()
        updater.download(
            latest.apkUrl,
            latest.versionName,
            { downloaded, total ->
                progressDialog.setProgress(DownloadProgress(downloaded, total))
            },
            object : ApkUpdater.DownloadCallback {
                override fun onSuccess(apk: java.io.File) {
                    progressDialog.dismiss()
                    if (!updater.install(apk)) {
                        GlassToast.show(activity, "启动安装失败，请手动安装")
                    }
                }

                override fun onFailure(message: String) {
                    progressDialog.fail(message)
                }
            },
        )
    }

    private fun appLabel(): String = try {
        val pm = activity.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(activity.packageName, 0)).toString()
    } catch (e: Exception) {
        "本应用"
    }

    /** 下载进度弹窗：横向进度条 + 一行文案（百分比/已下载量），失败时同框显示原因。 */
    private fun buildProgressDialog(): DownloadDialog {
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = JcUi.dp(activity, 4)
            setPadding(pad, pad, pad, 0)
        }
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            isIndeterminate = true // 总大小未知时用不确定态，不编造百分比
        }
        content.addView(bar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            JcUi.dp(activity, 6),
        ).apply { topMargin = JcUi.dp(activity, 8) })

        val label = TextView(activity).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(activity.resources.getColor(com.jerocine.player.R.color.jc_text_secondary))
            gravity = Gravity.START
            text = "准备下载…"
        }
        content.addView(label, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = JcUi.dp(activity, 8) })

        val dialog = JcDialog.custom(activity)
            .title("正在下载更新")
            .content(content)
            // 下载中途取消会留下半个包（见 ApkUpdater），且强制更新本来就不给退出 —— 一律不可取消
            .cancelable(false)
            .confirmButton("取消下载") { updater.cancel() }
            .show()
        return DownloadDialog(dialog, bar, label)
    }

    /** 进度弹窗的薄包装：把 [DownloadProgress] 映射到控件上。 */
    class DownloadDialog(
        private val dialog: android.app.AlertDialog,
        private val bar: ProgressBar,
        private val label: TextView,
    ) {
        fun show() = dialog.show()

        fun dismiss() {
            if (dialog.isShowing) dialog.dismiss()
        }

        fun setProgress(p: DownloadProgress) {
            if (p.hasTotal) {
                if (bar.isIndeterminate) bar.isIndeterminate = false
                bar.progress = p.percent
            } else {
                bar.isIndeterminate = true
            }
            label.text = p.label()
        }

        fun fail(message: String) {
            label.text = message
            if (dialog.isShowing) {
                // 失败后允许关掉：留着会让用户以为还在下
                dialog.setCancelable(true)
            }
            dismiss()
        }
    }

    private companion object {
        /**
         * 冷启动版本检查的超时。
         *
         * <p>3.5 秒的口径：正常冷启动网络请求 300ms~1s 就回来了；超过这个时间还没结果，
         * 说明网络差 —— 不能让「继续观看」跟着一起等（用户体感更差），先放行。
         */
        const val STARTUP_TIMEOUT_MS = 3_500L
    }
}