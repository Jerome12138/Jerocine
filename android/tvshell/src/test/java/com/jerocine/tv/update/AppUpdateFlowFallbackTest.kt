package com.jerocine.tv.update

import android.app.Activity
import android.app.AlertDialog
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.jerocine.player.update.ApkUpdater
import com.jerocine.shell.platform.SharedPrefsStore
import com.jerocine.shell.settings.ShellPrefs
import com.jerocine.shell.update.AppVersion
import com.jerocine.shell.update.UpdatePrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File
import java.util.concurrent.Executor

/**
 * 「装不上就把安装包存到下载目录」的兜底**必须由用户主动点击触发**（2026-12-27 用户追加约束）：
 * 「安装保存保底的操作，让有需要的用户主动点击下载，不要自动下载」。
 *
 * 锁四件事：
 * 1. 自动路径全失败（安装器拉不起、设置页也打不开）→ 只弹「要保存安装包吗？」，**不自动保存**（spy 0 次）；
 * 2. 用户点「保存安装包」才调 saveToPublicDownloads（spy 1 次），成功后给三步提示 +「尝试打开安装包」；
 * 3. 保存失败 → 失败原因写进弹窗（不静默），可点「重试保存」；
 * 4. 不点就关掉（点「忽略此版本」/ 返回键）→ 什么都不发生（spy 仍 0 次）。
 *
 * 用 Robolectric 真建弹窗、真点按钮，而不是只测文案：这条约束的坑全在「失败分支里是不是顺手就存了」。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppUpdateFlowFallbackTest {

    /** ApkUpdater 的替身：只记调用，不碰系统（MediaStore / 安装器）。 */
    class SpyUpdater(activity: Activity) : ApkUpdater(activity) {
        var saveCalls = 0
        var openSavedCalls = 0
        var settingsOpened = false
        var saveResult = ApkUpdater.SaveResult(true, "content://media/external/downloads/1", null)

        /** true = 安装器能拉起（系统安装器存在）；配合 canInstallPackages()=false 即「拉起但未授权」。 */
        var installStarted = false
        var installCalls = 0

        override fun install(apk: File): InstallLaunchResult {
            installCalls++
            return if (installStarted) InstallLaunchResult(true, "view", listOf("view: OK"))
            else InstallLaunchResult(false, null, listOf("view: NoActivity", "install_package: NoActivity"))
        }

        override fun openInstallPermissionSettings(): SettingsJumpResult =
            SettingsJumpResult(settingsOpened, if (settingsOpened) "settings" else null, listOf("settings: NoActivity"))

        /** 最后一次调用带进来的协作式取消信号（验「点取消后后台确实收到了」）。 */
        var lastCancel: ApkUpdater.CancelSignal? = null

        override fun saveToPublicDownloads(apk: File, displayName: String, cancel: ApkUpdater.CancelSignal?): SaveResult {
            saveCalls++
            lastCancel = cancel
            if (cancel != null && cancel.cancelled()) {
                return SaveResult(false, null, "已取消保存", true)
            }
            return saveResult
        }

        override fun openSavedPackage(uriString: String): InstallLaunchResult {
            openSavedCalls++
            return InstallLaunchResult(true, "view", listOf("view: OK"))
        }

        override fun canInstallPackages(): Boolean = canInstall

        /** 默认 false（未授权）；新用例可改 true。 */
        var canInstall = false

        /** cachedApk 的替身返回值（null = 没缓存包 → 走下载）。 */
        var cached: File? = null

        /** 最近一次 cachedApk 收到的 md5（验「接口下发的 md5 有没有传到校验那一步」）。 */
        var lastCachedMd5: String? = null

        override fun cachedApk(versionName: String?, versionCode: Long, md5: String?): File? {
            lastCachedMd5 = md5
            return cached
        }

        /** 非 null 时 download() 立即按失败回调（测「下载失败/中断要有提示」）。 */
        var downloadError: String? = null
        var downloadCalls = 0

        /** 最近一次 download() 收到的期望 md5（验接口下发的 md5 传下去了）。 */
        var lastDownloadMd5: String? = null

        /** true 时 download() 回调 onChecksumMismatch（测「下载后 md5 不符要报错」）。 */
        var checksumMismatch = false

        override fun download(
            url: String,
            versionName: String,
            md5: String?,
            progress: ApkUpdater.ProgressListener?,
            callback: ApkUpdater.DownloadCallback?,
        ) {
            downloadCalls++
            lastDownloadMd5 = md5
            if (checksumMismatch) {
                callback?.onChecksumMismatch(md5 ?: "", "00000000000000000000000000000000")
                return
            }
            callback?.onFailure(downloadError ?: "下载失败：未配置的替身回调")
        }
    }

    private fun version() = AppVersion(
        versionCode = 1208, versionName = "1.2.0", apkUrl = "https://x/a.apk", changelog = "", channel = 0,
    )

    private fun newFlow(exec: Executor = Executor { it.run() }): Triple<Activity, SpyUpdater, AppUpdateFlow> {
        val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val spy = SpyUpdater(activity)
        val flow = AppUpdateFlow(activity, spy, exec)
        return Triple(activity, spy, flow)
    }

    /** 可注入时钟（验「待装状态 24h 过期」而不是等 24 小时）。 */
    private fun newFlowWithClock(clock: () -> Long): Triple<Activity, SpyUpdater, AppUpdateFlow> {
        val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val spy = SpyUpdater(activity)
        val flow = AppUpdateFlow(activity, spy, Executor { it.run() }, clock)
        return Triple(activity, spy, flow)
    }

    private fun latestDialog(): AlertDialog? = ShadowAlertDialog.getLatestAlertDialog()

    /** 把弹窗里所有 TextView 的文案拼起来（JcDialog 的标题/正文都是 TextView，id 不必写死）。 */
    private fun textsOf(d: AlertDialog): String {
        val root = d.window?.decorView ?: return ""
        val out = StringBuilder()
        fun walk(v: View) {
            if (v is TextView) out.append(v.text).append('\n')
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out.toString()
    }

    /** JcDialog 的按钮是自定义外框里的两个 Button（不是 AlertDialog 自带的 BUTTON_POSITIVE/NEGATIVE）。 */
    private fun clickJcButton(d: AlertDialog, id: Int) {
        val b = d.findViewById<View>(id)
        assertNotNull("弹窗缺少按钮 view id=$id", b)
        b.performClick()
    }

    private fun jcButtonText(d: AlertDialog, id: Int): String =
        (d.findViewById<View>(id) as? TextView)?.text?.toString() ?: ""

    private fun tempApk(): File = File.createTempFile("Jerocine-1.2.0", ".apk").apply { deleteOnExit() }

    @Test
    fun `自动路径全失败只弹询问 不自动保存`() {
        val (_, spy, flow) = newFlow()
        flow.proceedInstall(tempApk(), version(), force = false)

        assertEquals("失败分支不许自动调保存", 0, spy.saveCalls)
        val d = latestDialog()
        assertNotNull("失败后应弹「要保存安装包吗」询问", d)
        assertTrue(textsOf(d!!).contains("要保存安装包吗"))
        assertEquals("保存安装包", jcButtonText(d, com.jerocine.player.R.id.jc_dialog_positive))
    }

    @Test
    fun `点保存安装包才触发保存 成功给三步提示与尝试打开按钮`() {
        val (_, spy, flow) = newFlow()
        flow.proceedInstall(tempApk(), version(), force = false)
        assertEquals(0, spy.saveCalls)

        clickJcButton(latestDialog()!!, com.jerocine.player.R.id.jc_dialog_positive)
        assertEquals("用户点了才调保存", 1, spy.saveCalls)
        val next = latestDialog()!!
        val text = textsOf(next)
        assertTrue(text.contains("安装包已保存"))
        assertTrue(text.contains("下载/Jerocine"))
        assertTrue(text.contains("文件管理"))
        assertEquals("尝试打开安装包", jcButtonText(next, com.jerocine.player.R.id.jc_dialog_positive))

        // 再点「尝试打开安装包」→ 走 openSavedPackage（用户点击才触发）
        clickJcButton(next, com.jerocine.player.R.id.jc_dialog_positive)
        assertEquals(1, spy.openSavedCalls)
    }

    @Test
    fun `保存失败把原因摆出来 不静默`() {
        val (_, spy, flow) = newFlow()
        spy.saveResult = ApkUpdater.SaveResult(false, null, "磁盘空间不足")
        flow.proceedInstall(tempApk(), version(), force = false)

        clickJcButton(latestDialog()!!, com.jerocine.player.R.id.jc_dialog_positive)
        assertEquals(1, spy.saveCalls)
        val fail = latestDialog()!!
        val text = textsOf(fail)
        assertTrue(text.contains("保存安装包失败"))
        assertTrue("失败原因必须给用户看", text.contains("磁盘空间不足"))
        assertEquals("重试保存", jcButtonText(fail, com.jerocine.player.R.id.jc_dialog_positive))
        // 「重试保存」也是用户点击才再存一次
        clickJcButton(fail, com.jerocine.player.R.id.jc_dialog_positive)
        assertEquals(2, spy.saveCalls)
    }

    @Test
    fun `设置返回仍未授权 再点去设置也失败时只弹询问 不自动保存`() {
        val (_, spy, flow) = newFlow()
        val apk = tempApk()
        spy.settingsOpened = true // 一次：设置页打开了 → 记下待装状态
        flow.proceedInstall(apk, version(), force = false)
        assertEquals(0, spy.saveCalls)

        flow.onHostResumed() // 返回仍未授权 → 弹「还没允许安装应用」
        val blocked = latestDialog()!!
        assertTrue(textsOf(blocked).contains("还没允许安装应用"))

        spy.settingsOpened = false // 这次设置页打不开（厂商整页缺失）
        clickJcButton(blocked, com.jerocine.player.R.id.jc_dialog_positive)
        assertEquals("去设置也失败时不许顺手自动保存", 0, spy.saveCalls)
        assertTrue("应改弹「要保存安装包吗」询问", textsOf(latestDialog()!!).contains("要保存安装包吗"))
    }

    @Test
    fun `点击保存后先出正在保存的进度提示 完成才换成结果`() {
        var pending: Runnable? = null
        val deferred = Executor { pending = it }
        val (_, spy, flow) = newFlow(deferred)
        flow.proceedInstall(tempApk(), version(), force = false)

        clickJcButton(latestDialog()!!, com.jerocine.player.R.id.jc_dialog_positive)
        assertNotNull("点了「保存安装包」应排进后台执行", pending)
        assertEquals("进度提示期间还没真正落盘", 0, spy.saveCalls)
        assertTrue(textsOf(latestDialog()!!).contains("正在保存安装包"))

        pending!!.run() // 后台复制完成 → 回主线程出结果
        assertEquals(1, spy.saveCalls)
        assertTrue(textsOf(latestDialog()!!).contains("安装包已保存"))
    }

    @Test
    fun `下载失败或中断有明确提示 不静默`() {
        val (_, spy, flow) = newFlow()
        spy.downloadError = "下载失败：HTTP 404"
        flow.startDownload(version(), force = false)

        val d = latestDialog()
        assertNotNull("下载失败后必须有可见提示（以前只写进进度窗文案随即关窗 = 静默）", d)
        val text = textsOf(d!!)
        assertTrue(text.contains("更新下载失败"))
        assertTrue("原因要给用户看", text.contains("HTTP 404"))
        assertEquals(0, spy.saveCalls)
    }

    @Test
    fun `不点就关掉 什么都不发生`() {
        val (activity, spy, flow) = newFlow()
        flow.proceedInstall(tempApk(), version(), force = false)

        val d = latestDialog()!!
        clickJcButton(d, com.jerocine.player.R.id.jc_dialog_negative)

        assertEquals("关掉询问后不许保存", 0, spy.saveCalls)
        assertEquals(0, spy.openSavedCalls)
        // 非强更：取消按钮就是「忽略此版本」→ 记进忽略名单（与既有口径一致）
        val prefs = UpdatePrefs(SharedPrefsStore.plain(activity, ShellPrefs.NAME))
        assertEquals(1208L, prefs.ignoredVersionCode())
    }

    @Test
    fun `安装器拉起了但未授权 仍给去设置与保存安装包出口`() {
        val (_, spy, flow) = newFlow()
        spy.installStarted = true // 系统安装器存在、已被拉起；但 canInstallPackages()=false
        flow.proceedInstall(tempApk(), version(), force = false)

        assertEquals("拉起安装器不等于保存", 0, spy.saveCalls)
        val d = latestDialog()
        assertNotNull("started=true 且未授权时不能静默结束（2026-12-27 复审 B-2）", d)
        val text = textsOf(d!!)
        assertTrue(text.contains("还没允许安装应用"))
        assertEquals("去设置", jcButtonText(d, com.jerocine.player.R.id.jc_dialog_positive))
        assertEquals("保存安装包", jcButtonText(d, com.jerocine.player.R.id.jc_dialog_negative))

        // 点「保存安装包」→ 才走保存（仍是用户点击才做）
        clickJcButton(d, com.jerocine.player.R.id.jc_dialog_negative)
        assertEquals(1, spy.saveCalls)
    }

    @Test
    fun `安装包已不在时 弹窗改为重新下载 不再出现保存安装包`() {
        val (activity, spy, flow) = newFlow()
        val apk = tempApk()
        spy.settingsOpened = true
        flow.proceedInstall(apk, version(), force = false) // 安装器拉不起 → 设置页打开 → 记待装
        apk.delete()
        flow.onHostResumed() // 仍未授权 + 缓存包没了 → 弹「还没允许安装应用」

        val d = latestDialog()!!
        val text = textsOf(d)
        assertTrue("要说明安装包已不在", text.contains("安装包已经不在了"))
        assertEquals("重新下载", jcButtonText(d, com.jerocine.player.R.id.jc_dialog_positive))
        assertEquals("忽略此版本", jcButtonText(d, com.jerocine.player.R.id.jc_dialog_negative))
        assertTrue("apk==null 时不应再出现「保存安装包」按钮", !text.contains("保存安装包"))

        clickJcButton(d, com.jerocine.player.R.id.jc_dialog_negative) // 忽略 → 不下载
        assertEquals(0, spy.downloadCalls)
        val prefs = UpdatePrefs(SharedPrefsStore.plain(activity, ShellPrefs.NAME))
        assertEquals(1208L, prefs.ignoredVersionCode())
    }

    @Test
    fun `待装状态过期后 清掉旧包并重新开始 不沿用旧状态`() {
        var clock = 1_000L
        val (_, spy, flow) = newFlowWithClock { clock }
        val apk = tempApk()
        spy.settingsOpened = true // 安装器拉不起 → 设置页打开 → 记下「待装」状态（带旧包路径）
        flow.proceedInstall(apk, version(), force = false)
        val installsSoFar = spy.installCalls // 这一次是「试着拉安装器」（installStarted=false）
        assertEquals(0, spy.downloadCalls)

        clock += 24L * 60 * 60 * 1000 + 1 // 超过 24h（PENDING_TTL_MS）
        flow.onHostResumed()

        assertEquals("过期后不许再拿旧状态去拉安装器/装旧包", installsSoFar, spy.installCalls)
        assertEquals("过期后不许自动重下", 0, spy.downloadCalls)
        assertTrue("过期要清掉旧包（不沿用旧包）", !apk.exists())
        val d = latestDialog()
        assertNotNull("过期不能静默：应重新弹出更新提示（重新开始）", d)
        assertTrue(textsOf(d!!).contains("发现新版本"))

        clickJcButton(d, com.jerocine.player.R.id.jc_dialog_positive) // 用户点「立即更新」→ 重新下载
        assertEquals("重新开始 = 重新下载", 1, spy.downloadCalls)

        // 待装状态已清：再回调 onHostResumed 不应再有任何动作
        flow.onHostResumed()
        assertEquals(installsSoFar, spy.installCalls)
    }

    @Test
    fun `保存进度可取消 点了取消后台收到信号 且不出成功弹窗`() {
        var pending: Runnable? = null
        val deferred = Executor { pending = it }
        val (_, spy, flow) = newFlow(deferred)
        flow.proceedInstall(tempApk(), version(), force = false)
        clickJcButton(latestDialog()!!, com.jerocine.player.R.id.jc_dialog_positive) // 「保存安装包」
        val saving = latestDialog()!!
        assertTrue(textsOf(saving).contains("正在保存安装包"))
        assertEquals(
            "保存进度弹窗要有明确的取消按钮（2026-12-27 复审 ⑥）",
            "取消保存",
            jcButtonText(saving, com.jerocine.player.R.id.jc_dialog_positive),
        )

        clickJcButton(saving, com.jerocine.player.R.id.jc_dialog_positive) // 点「取消保存」
        pending!!.run() // 后台复制循环查标志后自己停手（协作式，不是强杀线程）
        assertEquals(1, spy.saveCalls)
        assertTrue("取消信号必须传到后台任务", spy.lastCancel?.cancelled() == true)
        val after = latestDialog()!!
        assertTrue("取消后不能弹「安装包已保存」", !textsOf(after).contains("安装包已保存"))
        assertTrue("取消不是失败，不弹失败框", !textsOf(after).contains("保存安装包失败"))
    }

    /**
     * 2026-12-29：拉起过系统安装器、回到 App 版本号没变（没装上 —— 坚果投影仪厂商安装器把包
     * 拷进私有目录后 defcontainer 读不了，报 INSTALL_FAILED_INVALID_APK）—— 不能静默结束，
     * 要弹「安装未完成」+ 主按钮「重新安装」（复用缓存包，**不重新下载**）。
     */
    @Test
    fun `安装器拉起后回到 App 版本没变 弹安装未完成 重新安装不重新下载`() {
        val (_, spy, flow) = newFlow()
        spy.installStarted = true
        spy.canInstall = true
        val apk = tempApk()
        flow.proceedInstall(apk, version(), force = false)
        assertEquals("拉起安装器后不弹别的窗（用户在系统安装器里）", null, latestDialog())

        flow.onHostResumed()
        val d = latestDialog()
        assertNotNull("没装上回到 App 必须有可见的下一步（以前这里什么都不弹）", d)
        val text = textsOf(d!!)
        assertTrue(text.contains("安装未完成"))
        assertEquals("重新安装", jcButtonText(d, com.jerocine.player.R.id.jc_dialog_positive))
        assertEquals("保存安装包", jcButtonText(d, com.jerocine.player.R.id.jc_dialog_negative))

        val installsBefore = spy.installCalls
        clickJcButton(d, com.jerocine.player.R.id.jc_dialog_positive) // 「重新安装」
        assertEquals("重新安装 = 再拉一次安装器（同一份缓存包）", installsBefore + 1, spy.installCalls)
        assertEquals("重新安装不重新下载", 0, spy.downloadCalls)
    }

    @Test
    fun `安装未完成且缓存包不在 主按钮改重新下载`() {
        val (_, spy, flow) = newFlow()
        spy.installStarted = true
        spy.canInstall = true
        val apk = tempApk()
        flow.proceedInstall(apk, version(), force = false)
        apk.delete()
        flow.onHostResumed()

        val d = latestDialog()!!
        val text = textsOf(d)
        assertTrue(text.contains("安装未完成"))
        assertEquals("重新下载", jcButtonText(d, com.jerocine.player.R.id.jc_dialog_positive))
        assertEquals("忽略此版本", jcButtonText(d, com.jerocine.player.R.id.jc_dialog_negative))
        assertTrue("没包可存，不应再出现保存安装包", !text.contains("保存安装包"))
        clickJcButton(d, com.jerocine.player.R.id.jc_dialog_positive)
        assertEquals(1, spy.downloadCalls)
    }

    @Test
    fun `版本号已变（装上了）回到 App 不再弹安装未完成`() {
        val (_, spy, flow) = newFlow()
        spy.installStarted = true
        spy.canInstall = true
        // 目标版本号 0 <= 已安装（Robolectric 下读到 0）→ 视为已装上
        val installed = AppVersion(versionCode = 0, versionName = "1.2.0", apkUrl = "https://x/a.apk", changelog = "", channel = 0)
        flow.proceedInstall(tempApk(), installed, force = false)
        flow.onHostResumed()
        assertEquals("装上了就不该再弹「安装未完成」", null, latestDialog())
    }

    @Test
    fun `有同版本已验签的缓存包时 立即更新不重新下载 直接拉安装器`() {
        val (_, spy, flow) = newFlow()
        spy.cached = tempApk()
        spy.installStarted = true
        spy.canInstall = true
        val v = version().copy(md5 = "098f6bcd4621d373cade4e832627b4f6")
        flow.startDownload(v, force = false)
        assertEquals("有缓存包就不该重新下载", 0, spy.downloadCalls)
        assertEquals("直接走安装（复用缓存包）", 1, spy.installCalls)
        assertEquals("接口下发的 md5 要传到缓存校验那一步", "098f6bcd4621d373cade4e832627b4f6", spy.lastCachedMd5)
    }

    /**
     * 2026-12-29 用户：正常下载后也要校验 MD5，不符给异常提示（不是网络失败的文案）。
     */
    @Test
    fun `下载后 md5 校验不符 弹安装包校验失败 不拉安装器`() {
        val (_, spy, flow) = newFlow()
        spy.checksumMismatch = true
        spy.installStarted = true
        spy.canInstall = true
        val v = version().copy(md5 = "098f6bcd4621d373cade4e832627b4f6")
        flow.startDownload(v, force = false)

        assertEquals("下载时要把期望 md5 传下去", "098f6bcd4621d373cade4e832627b4f6", spy.lastDownloadMd5)
        assertEquals("校验不过绝不能去装", 0, spy.installCalls)
        val d = latestDialog()
        assertNotNull("md5 不符必须有可见提示", d)
        val text = textsOf(d!!)
        assertTrue(text.contains("安装包校验失败"))
        assertTrue("要说明原因（MD5 不一致）", text.contains("MD5"))
        assertTrue("要说明已删除这份包", text.contains("已删除"))
        assertTrue("期望/实际 md5 要摆出来", text.contains("098f6bcd4621d373cade4e832627b4f6"))
        assertTrue(text.contains("00000000000000000000000000000000"))
        assertEquals(0, spy.saveCalls)
    }
}
