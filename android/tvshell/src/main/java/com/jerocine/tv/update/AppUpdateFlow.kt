package com.jerocine.tv.update

import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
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
import com.jerocine.shell.update.UpdateSaveFallback
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.Executor
import java.util.concurrent.Executors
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
 * - 强制：弹窗不可取消、无负向按钮；忽略名单对它无效（判定见 `UpdateDecider`）。
 * - 可选：可取消（返回键也算），负向按钮是「忽略此版本」，把该 versionCode 写进忽略名单 ——
 *   同版本不再打扰，服务端发了更高的 versionCode 会重新提示。
 *
 * ## 装不上时怎么办（2026-12-27 二版，按用户口径重排）
 *
 * 主路径**反转**：下载完**先直接拉系统安装器**（`ApkUpdater.install`：ACTION_VIEW →
 * ACTION_INSTALL_PACKAGE，每级先 resolveActivity 探活、失败记原因）——
 * 不再拿「安装未知应用」授权当闸门（有机型 `canRequestPackageInstalls()` 假阴性，
 * 所以它只作提示：拉了安装器但未授权时给一条 toast）。
 *
 * 自动路径走不通时逐级退：
 * 1. 安装器拉不起 → 系统设置候选链（`openInstallPermissionSettings` → `InstallPermissionNav.routes`），
 *    每条先探活再启、失败不静默；返回时已授权就**直接接着装**（不重新下载），
 *    仍未授权就再弹提示与下一步（[showPermissionStillBlocked]，**不静默结束**）；
 * 2. 设置页也全打不开（或用户仍装不上）→ **只弹询问、不自动保存**（2026-12-27 用户：
 *    「安装保存保底的操作，让有需要的用户主动点击下载，不要自动下载」）：
 *    用户点了「保存安装包」才去 [saveFallback]（API 29+ MediaStore 免权限 / 旧版公共目录），
 *    保存成功给用户视角的三步提示 +「尝试打开安装包」（[UpdatePrompt.saveFallbackSaved]）；
 *    不点就关掉（或返回键）→ 什么都不发生。
 * 3. 强更**也能出去**：保存兜底弹窗有「知道了」（只关窗、不写忽略名单），
 *    仍未授权弹窗有「保存安装包」—— 强更不可忽略，但不能把用户锁死。
 * 4. 去设置返回的「待装」状态有 24h 过期（[PENDING_TTL_MS]）：过期不再突然把旧版装上去。
 *
 * ## 为什么下载期间要自己画进度
 *
 * 投影仪上一个几十 MB 的包可能下几分钟。只给一条 toast「开始下载」的话，
 * 用户完全不知道还要等多久、也分不清"卡住了"和"在下"。所以下载走一个**不可取消**的
 * 进度弹窗（下载本身可被返回键终止？不 —— 中途终止会留下 to 半个包，见 [ApkUpdater]），
 * 失败时把原因直接写在同一个弹窗里。
 */
class AppUpdateFlow(
    private val activity: Activity,
    /** 默认就是 [ApkUpdater]；单测可注入子类做 spy（断言「没点按钮就不保存」） */
    private val updater: ApkUpdater = ApkUpdater(activity),
    /** 「保存安装包」的后台执行器（单线程，复制几十 MB 不占主线程）；单测可传直通执行器 */
    private val saveExecutor: Executor = Executors.newSingleThreadExecutor(),
    /** 时钟（单测可注入可控时钟验「待装状态过期」） */
    private val now: () -> Long = System::currentTimeMillis,
) {

    private val prefs by lazy {
        UpdatePrefs(SharedPrefsStore.plain(activity, ShellPrefs.NAME))
    }

    /** 等用户去系统设置授权的那条更新（返回时自动续跑）；null = 没在等 */
    private var pendingAfterSettings: PendingInstall? = null

    /**
     * @param apkPath 已下载并验签的安装包（回来自动接着装，不重新下载）；空 = 缓存被清了
     * @param atMs    记下这条的时刻（epoch ms）—— 超过 [PENDING_TTL_MS] 不再自动续跑
     */
    private data class PendingInstall(
        val version: AppVersion,
        val force: Boolean,
        val apkPath: String?,
        val atMs: Long,
    )

    /**
     * 刚拉起过系统安装器（2026-12-29）：回到 App 时版本号还没变 = 没装上。
     *
     * <p>为什么需要它：拉起安装器后我们就不再持有流程（用户在系统安装器里点）。
     * 装上时进程会被系统替换，这里根本走不到；装失败（如坚果投影仪厂商安装器把包
     * 拷进私有目录后 defcontainer 读不了）回到 App 以前什么都不弹 —— 用户只看到
     * 「安装失败」却不知道下一步。
     */
    private var pendingAfterInstaller: PendingInstall? = null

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
     * 宿主 onResume 时调用（[com.jerocine.tv.NativeShellActivity.onResume]）。
     *
     * 用户被引导去系统设置开「安装未知应用」，返回时：
     * - 已授权 → 用**已下载的包**直接接着装（不重新下载）；
     * - 仍未授权 → 重新给提示与下一步（[showPermissionStillBlocked]），**不静默结束**
     *   （以前这里什么都不做，观感就是用户报的「点了没反应」）；
     * - 过期（> [PENDING_TTL_MS]）→ 清掉待装状态与旧包，**明确告诉用户并重新开始**
     *   （2026-12-27 复审 N-3/⑧：过期不能悄悄失效 —— 只写一行日志，用户什么也看不到）；
     * - 已授权且包还在 → 直接接着装；包被清掉 → 重新下。
     */
    fun onHostResumed() {
        pendingAfterInstaller?.let { p ->
            pendingAfterInstaller = null
            handleAfterInstaller(p)
        }
        val pending = pendingAfterSettings ?: return
        pendingAfterSettings = null
        if (now() - pending.atMs > PENDING_TTL_MS) {
            // 过期：清掉旧包（不沿用）、给用户一句可见的反馈，再把更新弹窗重新弹一次（重新开始）
            Log.i(TAG, "待装状态已过期（>${PENDING_TTL_MS}ms），清旧包并重新开始")
            pending.apkPath?.let { runCatching { File(it).delete() } }
            GlassToast.show(activity, "上次下载已过期，已重新开始")
            showIfAvailable(pending.version, manual = false)
            return
        }
        val apk = pending.apkPath?.let { File(it) }?.takeIf { it.exists() }
        if (updater.canInstallPackages()) {
            if (apk != null) proceedInstall(apk, pending.version, pending.force)
            else startDownload(pending.version, pending.force) // 缓存包被系统清了 → 只能重下
            return
        }
        showPermissionStillBlocked(pending.version, pending.force, apk)
    }

    /**
     * 拉起过系统安装器、回到 App 了（2026-12-29）：版本号没变 → 没装上，给可见的下一步。
     *
     * - 版本已变（装上了）→ 什么都不做（多数情况下进程已被替换，根本走不到这里）；
     * - 超过 [PENDING_TTL_MS] 才回来 → 不打扰（可能用户自己去干了别的）；
     * - 否则弹「安装未完成」：主按钮「重新安装」用**同一份缓存包**（不重新下载），
     *   副按钮「保存安装包」存到「下载/Jerocine」用文件管理点开装（坚果上实测能装上）。
     */
    private fun handleAfterInstaller(p: PendingInstall) {
        if (currentVersionCode() >= p.version.versionCode) return
        if (now() - p.atMs > PENDING_TTL_MS) return
        val apk = p.apkPath?.let { File(it) }?.takeIf { it.exists() }
        showInstallFailed(p.version, p.force, apk)
    }

    /**
     * 「安装未完成」弹窗（2026-12-29）：主按钮重新安装（同一份缓存包，不重新下载）/ 缓存包不在时重新下载；
     * 副按钮保存安装包（缓存包不在时是忽略此版本 / 知道了）。
     */
    private fun showInstallFailed(latest: AppVersion, force: Boolean, apk: File?) {
        val content = if (apk == null) UpdatePrompt.installFailedNoPackage(appLabel(), force)
        else UpdatePrompt.installFailed(appLabel(), force)
        var acted = false
        val dialog = JcDialog.message(activity)
            .title(content.title)
            .message(content.message)
            .cancelable(content.canCancel)
            .confirmButton(content.confirmLabel) {
                acted = true
                if (apk != null) proceedInstall(apk, latest, force) // 同一份缓存包，不重新下载
                else startDownload(latest, force)
            }
        if (content.cancelLabel != null) {
            dialog.cancelButton(content.cancelLabel) {
                acted = true
                if (apk != null) saveFallback(apk, latest, force)
                else if (!force) markIgnored(latest.versionCode)
            }
        }
        val shown = dialog.show()
        if (content.canCancel) {
            shown.setOnDismissListener { if (!acted) markIgnored(latest.versionCode) }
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
            currentVersionName = currentVersionName(),
        )
        if (!decision.available || latest == null) return false

        val content = UpdatePrompt.build(latest, decision.force)
        // 点按钮关闭的由按钮自己负责语义（「立即更新」不能算忽略）；只有返回键/点外部关闭
        // 才按「忽略此版本」记。之前没这个标记，点「立即更新」关窗时 dismiss 回调也把
        // versionCode 写进了忽略名单 —— 下载失败后下次启动就不再提示了。
        var acted = false
        val dialog = JcDialog.message(activity)
            .title(content.title)
            .message(content.message)
            .cancelable(content.canCancel)
            .confirmButton(content.confirmLabel) {
                acted = true
                startDownload(latest, decision.force)
            }
        if (content.cancelLabel != null) {
            dialog.cancelButton(content.cancelLabel) {
                acted = true
                markIgnored(latest.versionCode)
            }
        }
        val shown = dialog.show()
        // 可选更新按**返回键**关闭：语义与「忽略此版本」相同。
        // 不记忽略的话，用户每开一次应用就被问一次 —— 那不是"可选"，是骚扰。
        // 强制更新 cancelable=false，走不到这里（保险起见再判一次 canCancel）。
        if (content.canCancel) {
            shown.setOnDismissListener {
                if (!acted) markIgnored(latest.versionCode)
            }
        }
        return true
    }

    /**
     * 记「忽略此版本」：只管更大号（2026-12-27 评审 N-4）。
     *
     * 以前两处弹窗的忽略按钮直接 set，没有主弹窗那侧的 `>` 守卫 —— 服务端删行回落到更小号后
     * （手动检查会绕过忽略弹出旧版），点忽略会把名单写**低**，等真正的新版回来又会被再提示。
     */
    private fun markIgnored(versionCode: Long) {
        if (versionCode > prefs.ignoredVersionCode()) {
            prefs.setIgnoredVersionCode(versionCode)
        } else {
            Log.i(TAG, "忽略名单不回退：当前 ${prefs.ignoredVersionCode()} ≥ 本次 $versionCode")
        }
    }

    /** 下载（不先卡授权 —— 授权与否只在装的时候作提示/引导）。 */
    internal fun startDownload(latest: AppVersion, force: Boolean) {
        // 2026-12-29：同版本已下载、md5 对得上且验签通过的缓存包直接复用（安装失败后重试不重新下载）
        val cached = updater.cachedApk(latest.versionName, latest.versionCode, latest.md5)
        if (cached != null) {
            Log.i(TAG, "复用已下载并验签的安装包（跳过下载）: " + cached.absolutePath)
            proceedInstall(cached, latest, force)
            return
        }
        val progressDialog = buildProgressDialog()
        progressDialog.show()
        updater.download(
            latest.apkUrl,
            latest.versionName,
            latest.md5,
            { downloaded, total ->
                progressDialog.setProgress(DownloadProgress(downloaded, total))
            },
            object : ApkUpdater.DownloadCallback {
                override fun onSuccess(apk: File) {
                    progressDialog.dismiss()
                    // 主路径：下载完**先直接拉系统安装器**（不再先弹「需要允许安装应用」挡路）
                    proceedInstall(apk, latest, force)
                }

                override fun onFailure(message: String) {
                    progressDialog.fail(message)
                    // fail() 只把原因写进进度窗文案随即关窗 → 用户什么也看不到。
                    // 这里再弹一个明确的结果框（2026-12-27 用户：下载失败/中断要有提示，不静默）。
                    showDownloadFailed(message)
                }

                // 2026-12-29 用户：下载后也要校验 MD5，不符给异常提示（不是网络失败，单独弹）
                override fun onChecksumMismatch(expected: String, actual: String) {
                    progressDialog.dismiss()
                    val content = UpdatePrompt.checksumFailed(expected, actual)
                    JcDialog.message(activity)
                        .title(content.title)
                        .message(content.message)
                        .cancelable(content.canCancel)
                        .confirmButton(content.confirmLabel)
                        .show()
                }
            },
        )
    }

    /** 下载失败/中断（校验不过、网络断、HTTP 错）：把原因给用户看（不静默）。 */
    private fun showDownloadFailed(message: String) {
        val content = UpdatePrompt.downloadFailed(message)
        JcDialog.message(activity)
            .title(content.title)
            .message(content.message)
            // 只是提示，不拦路（2026-12-27 复审 ④）：按 content.canCancel 设为可取消
            .cancelable(content.canCancel)
            .confirmButton(content.confirmLabel)
            .show()
    }

    /**
     * 拿到已验签的安装包之后的编排（2026-12-27 按用户口径重排）。
     *
     * 1. 先直接拉系统安装器（VIEW → INSTALL_PACKAGE，各先探活）；
     *    `canRequestPackageInstalls()` 为 false **只作提示**（有机型假阴性），不当闸门；
     * 2. 安装器拉不起 → 系统设置候选链（去设置开授权，回来接着装）；
     * 3. 设置页也全打不开 → 弹「要保存安装包吗？」（[showSaveOfferDialog]）——
     *    **只有用户点了「保存安装包」才写公共目录**，不点关掉就什么都不发生。
     */
    internal fun proceedInstall(apk: File, latest: AppVersion, force: Boolean) {
        val launch = updater.install(apk)
        if (launch.started) {
            // 2026-12-27 复审 B-2：安装器拉起了但系统还没给「安装未知应用」授权时，
            // 不能只弹一条 toast 就结束 —— 那样「去设置 / 保存安装包」两条出口全不可达
            // （雷鸟上安装器存在、授权页缺失，正是这条路径）。复用同一个弹窗：
            // 用户从安装器回来看到的就是「去设置 / 保存安装包」的下一步。
            if (!updater.canInstallPackages()) {
                showPermissionStillBlocked(latest, force, apk)
            } else {
                // 2026-12-29：记下「刚拉起过安装器」——回到 App 时版本号还没变 = 没装上，
                // 在 onHostResumed 里给「重新安装 / 保存安装包」的可见下一步（不静默结束）。
                pendingAfterInstaller = PendingInstall(latest, force, apk.absolutePath, now())
            }
            return
        }
        Log.w(TAG, "安装器拉不起: " + launch.attempts)
        if (openSettingsForInstall(latest, force, apk)) return
        // 自动路径全失败：**只弹询问，不自动保存/下载**（用户点了按钮才做）
        showSaveOfferDialog(apk, latest, force)
    }

    /**
     * 打开设置候选链；成功则记待装状态（等用户返回），返回 true；全失败返回 false。
     */
    private fun openSettingsForInstall(latest: AppVersion, force: Boolean, apk: File): Boolean {
        val result = updater.openInstallPermissionSettings()
        if (!result.opened) {
            Log.w(TAG, "所有安装权限设置入口都打不开: " + result.attempts)
            return false
        }
        pendingAfterSettings = PendingInstall(latest, force, apk.absolutePath, now())
        return true
    }

    /** 用户从设置返回但系统仍不允许安装（2026-12-27 评审 N-1）：把「点了没反应」变成可见的下一步。 */
    private fun showPermissionStillBlocked(latest: AppVersion, force: Boolean, apk: File?) {
        // 2026-12-27 复审 ①：安装包已被系统清掉（apk == null）时，不能拿「去设置 / 保存安装包」
        // 两个文案去干「重新下载」同一件事（文案与动作对不上）。换一套说清的文案：
        // 主按钮「重新下载」、副按钮「忽略此版本 / 知道了」，不再出现「保存安装包」。
        val content = if (apk == null) UpdatePrompt.permissionStillBlockedNoPackage(appLabel(), force)
        else UpdatePrompt.permissionStillBlocked(appLabel(), force)
        var acted = false
        val dialog = JcDialog.message(activity)
            .title(content.title)
            .message(content.message)
            .cancelable(content.canCancel)
            .confirmButton(content.confirmLabel) {
                acted = true
                if (apk != null) {
                    // 设置页也打不开了 → 弹「要不要保存安装包」的询问，**不自动保存**
                    if (!openSettingsForInstall(latest, force, apk)) showSaveOfferDialog(apk, latest, force)
                } else {
                    // 缓存包没了：重下（授权已给的话装得起来，没给会再走一遍提示）
                    startDownload(latest, force)
                }
            }
        if (content.cancelLabel != null) {
            dialog.cancelButton(content.cancelLabel) {
                acted = true
                if (apk != null) saveFallback(apk, latest, force) else if (!force) markIgnored(latest.versionCode)
            }
        }
        val shown = dialog.show()
        if (content.canCancel) {
            shown.setOnDismissListener { if (!acted) markIgnored(latest.versionCode) }
        }
    }

    /**
     * 自动路径全失败后**只问一句**（2026-12-27 用户：不许自动保存/下载）：
     * 用户点「保存安装包」才 [saveFallback]；不点、按返回键或点「忽略此版本 / 知道了」→ 什么都不发生。
     */
    private fun showSaveOfferDialog(apk: File, latest: AppVersion, force: Boolean) {
        val content = UpdatePrompt.saveFallbackOffer(force)
        var acted = false
        val dialog = JcDialog.message(activity)
            .title(content.title)
            .message(content.message)
            .cancelable(content.canCancel)
            .confirmButton(content.confirmLabel) {
                acted = true
                saveFallback(apk, latest, force) // 用户点了「保存安装包」才动文件
            }
        if (content.cancelLabel != null) {
            dialog.cancelButton(content.cancelLabel) {
                acted = true
                if (!force) markIgnored(latest.versionCode)
            }
        }
        val shown = dialog.show()
        shown.setOnDismissListener {
            // 非强更：关掉（返回键/点外部）与「忽略此版本」同义；强更：只关窗，不写忽略
            if (!acted && !force) markIgnored(latest.versionCode)
        }
    }

    /**
     * 所有自动路径都装不上时的兜底（2026-12-27 用户点名要的）：把安装包落到用户找得到的地方。
     *
     * <p>**只在用户点了「保存安装包」之后才会走到这里**（2026-12-27 用户：不许自动保存/下载）。
     * 点下去先弹「正在保存安装包…」（后台复制/插 MediaStore，不冻主线程），完成后回主线程出结果：
     * 成功 → 三步提示 +「尝试打开安装包」（[showSavedDialog]）；失败 → 原因 +「重试保存」（[showSaveFailed]）。
     * 异常也兜成失败弹窗（不静默 —— 静默又回到「点了没反应」）。
     * 进度弹窗**可取消**（2026-12-27 复审 ⑥）：点取消/按返回只是协作式叫停后台复制，结果按
     * `SaveResult.cancelled` 区分 —— 只给一句「已取消保存」，不弹成功/失败框。
     */
    private fun saveFallback(apk: File, latest: AppVersion, force: Boolean) {
        // 2026-12-27 复审 ⑥：保存进度弹窗**可取消**；取消是协作式的 —— 后台复制循环查这个标志
        // 后自己停手并清掉临时文件（不是强杀线程），公共目录里不会留下半截 apk。
        val cancelled = AtomicBoolean(false)
        var finished = false
        val saving = JcDialog.message(activity)
            .title(SAVING_TITLE)
            .message("正在把安装包保存到「${UpdateSaveFallback.USER_LABEL}」…")
            .cancelable(true)
            .confirmButton(CANCEL_SAVE_LABEL) { cancelled.set(true) }
            .show()
        // 按返回键/点外部关窗：同样算取消（否则窗口没了、后台还在复制）
        saving.setOnDismissListener { if (!finished) cancelled.set(true) }
        saveExecutor.execute {
            val result = try {
                updater.saveToPublicDownloads(apk, apk.name, ApkUpdater.CancelSignal { cancelled.get() })
            } catch (e: Exception) {
                Log.w(TAG, "保存安装包异常", e)
                ApkUpdater.SaveResult(false, null, "保存失败：" + (e.message ?: e.javaClass.simpleName))
            }
            activity.runOnUiThread {
                finished = true
                if (saving.isShowing) saving.dismiss()
                when {
                    result.cancelled -> GlassToast.show(activity, "已取消保存")
                    !result.ok -> showSaveFailed(apk, latest, force, result.reason ?: "未知原因")
                    else -> showSavedDialog(latest, force, result.uri)
                }
            }
        }
    }

    /** 保存成功：用户视角三步提示 + 「尝试打开安装包」。强更也有出口（「知道了」只关窗、不写忽略）。 */
    private fun showSavedDialog(latest: AppVersion, force: Boolean, uri: String?) {
        val content = UpdatePrompt.saveFallbackSaved(force)
        var acted = false
        val dialog = JcDialog.message(activity)
            .title(content.title)
            .message(content.message)
            .cancelable(content.canCancel)
            .confirmButton(content.confirmLabel) {
                acted = true
                val r = updater.openSavedPackage(uri)
                if (!r.started) {
                    Log.w(TAG, "保存后的安装包也打不开: " + r.attempts)
                    GlassToast.show(activity, "打不开安装器，请按步骤用「文件管理」找到安装包")
                }
            }
        if (content.cancelLabel != null) {
            dialog.cancelButton(content.cancelLabel) {
                acted = true
                if (!force) markIgnored(latest.versionCode)
            }
        }
        val shown = dialog.show()
        if (!force) {
            shown.setOnDismissListener { if (!acted) markIgnored(latest.versionCode) }
        }
    }

    /** 保存失败：把原因摆出来 + 「重试保存」（不能静默吞掉原因）。 */
    private fun showSaveFailed(apk: File, latest: AppVersion, force: Boolean, reason: String) {
        val content = UpdatePrompt.saveFallbackFailed(reason, force)
        var acted = false
        val dialog = JcDialog.message(activity)
            .title(content.title)
            .message(content.message)
            .cancelable(content.canCancel)
            .confirmButton(content.confirmLabel) {
                acted = true
                saveFallback(apk, latest, force) // 「重试保存」
            }
        if (content.cancelLabel != null) {
            dialog.cancelButton(content.cancelLabel) {
                acted = true
                if (!force) markIgnored(latest.versionCode)
            }
        }
        val shown = dialog.show()
        if (!force) {
            shown.setOnDismissListener { if (!acted) markIgnored(latest.versionCode) }
        }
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
        const val TAG = "AppUpdateFlow"

        /** 「正在保存安装包」进度弹窗的标题（保存期间可见的反馈） */
        const val SAVING_TITLE = "正在保存安装包"

        /** 保存进度弹窗的正向按钮：用户点了才协作式叫停后台复制（2026-12-27 复审 ⑥） */
        const val CANCEL_SAVE_LABEL = "取消保存"

        /**
         * 「等用户去设置授权」的待装状态过期时间（24h）。
         *
         * 没有它的话：用户从设置页按 HOME 走了、很久之后从桌面重开（进程还在）→
         * onResume 又把那个旧版本装上去/或者白丢状态（2026-12-27 评审 N-3）。
         */
        const val PENDING_TTL_MS = 24 * 60 * 60 * 1000L

        /**
         * 冷启动版本检查的超时。
         *
         * <p>3.5 秒的口径：正常冷启动网络请求 300ms~1s 就回来了；超过这个时间还没结果，
         * 说明网络差 —— 不能让「继续观看」跟着一起等（用户体感更差），先放行。
         */
        const val STARTUP_TIMEOUT_MS = 3_500L
    }
}