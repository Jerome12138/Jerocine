package com.jerocine.app

import android.app.Application
import coil.Coil
import coil.ImageLoader
import com.jerocine.player.JerocinePlayer
import com.jerocine.player.data.CrashLog
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.platform.ServiceLocatorPlatform

/**
 * 单包唯一 Application —— 进程级初始化必须住在宿主 :app。
 *
 * 2026-10-12 从 `:tvshell`（原 `com.jerocine.tv`）迁来：Application 是**进程级**的，
 * 与它并列的 `EntryRouterActivity` / packageName / 版本号都在宿主，它却住在"原生壳"库里，
 * 语义错位（详见 `docs/单包合并架构复盘与共性件组织方案-2026-10-12.md` §3）。
 *
 * 内容为应用级初始化（全应用唯一一套）：
 * 依赖方向 :app → :tvshell，因此这里引用 tvshell 的 ServiceLocator 是允许的。
 */
class JerocineApp : Application() {
    /** 遥测/崩溃接线只装一次（幂等）；遥测开关关闭时连崩溃处理器也不注册。 */
    private val telemetryInstalled = mutableSetOf<String>()
    /** 启动事件与崩溃报告共用的队列（安装时创建）。 */
    private var telemetryClient: com.jerocine.shell.telemetry.TelemetryClient? = null

    private fun installTelemetryOnce() {
        val sp = getSharedPreferences(com.jerocine.shell.settings.ShellPrefs.NAME, MODE_PRIVATE)
        val enabled = sp.getBoolean("jc-telemetry-enabled", true)
        // 共享的遥测客户端：启动事件与崩溃报告都进同一个队列（批上限 20，失败不清队列）
        telemetryClient = com.jerocine.shell.telemetry.TelemetryClient(NoopTransport(), enabled)
        telemetryInstalled.clear()
        // 崩溃报告落地：写盘 + 入队；写盘失败就地吞（保崩溃交回）
        val sink = com.jerocine.shell.telemetry.CrashTelemetrySink(
            client = telemetryClient!!,
            persist = { line ->
                java.io.File(filesDir, "telemetry-crash.log").appendText(line + "\n")
            },
        )
        com.jerocine.shell.telemetry.TelemetryWiring.installOnce(
            telemetryInstalled, "crash", enabled,
        ) {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            val handler = com.jerocine.shell.telemetry.ChainedCrashHandler(
                next = { t -> previous?.uncaughtException(Thread.currentThread(), t) },
                executor = { r -> Thread(r, "jc-crash-async").start() },
                enqueue = { report -> sink.enqueue(report) },
            )
            Thread.setDefaultUncaughtExceptionHandler { _, e -> handler.handle(e) }
        }
        // 启动事件：沿用 Task 25 的「每安装每本地日一条」，仅此处接线
        if (enabled) {
            telemetryClient?.recordStartOnce(java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()))
        }
    }

    private class NoopTransport : com.jerocine.shell.telemetry.TelemetryTransport {
        override fun post(events: List<com.jerocine.shell.telemetry.TelemetryEvent>): Boolean = false
    }


    override fun onCreate() {
        super.onCreate()

        // 全局未捕获异常落盘(环形保留 5 份, 诊断页可见摘要) —— 最先装, 让后续初始化
        // 期间的崩溃也有现场。报告写 filesDir/crashes/, 写完交回系统原 handler, 崩溃流程不变。
        CrashLog.install(this)

        // 构建期域名注入(私有构建层持有真实值; 公开仓自构建落 .invalid 占位):
        //   API_BASE = 原生接口根(含 /api, 形状同前端 VITE_API_BASE) —— 接口域运行时不可变;
        //   WEB_BASE = 出厂站点地址（设备码登录页等仍用它拼地址，设置抽屉可改）。
        // M3 Task 19：视觉/动效门面启动时解析一次（档位 + 系统动画开关）并缓存。
        // 不存在「远端策略 / 灰度分桶 / 用户选择」这类入口，
        // 那套拉取与写入（ShellPolicyFetcher / ShellPolicyStore）已一并移除。
        installTelemetryOnce()

        com.jerocine.player.ui.JcVisual.init(this)
        ServiceLocatorPlatform.init(
            this,
            injectedApiBase = BuildConfig.JEROCINE_API_BASE,
            injectedWebBase = BuildConfig.JEROCINE_WEB_BASE,
        )

        // 把壳层能力注入公共播放模块(播放器本身不硬编码域名/TLS 策略):
        //  - mediaClient: 放宽 TLS + 浏览器 UA 的媒体链, 老设备 CA 太旧时也能拉流
        JerocinePlayer.config().setMediaClient(ServiceLocator.mediaClient)

        // Coil 用媒体 OkHttp：老设备系统 CA 太旧，第三方图床 CDN（img.lzipic.com 等）现代根证书
        // 验不过（Trust anchor not found），海报全空白；媒体链放宽 TLS + 浏览器 UA（绕豆瓣 418）。
        Coil.setImageLoader(
            ImageLoader.Builder(this)
                .okHttpClient(ServiceLocator.mediaClient)
                // LITE 低配档(2026-12-25): 图片内存缓存压小 —— Coil 默认占可用堆 25%,
                // 1.9GB 设备上给内存池留余量(与播放缓冲/弹幕对象图争堆)。
                .apply {
                    if (com.jerocine.player.ui.JcVisual.currentTier()
                            == com.jerocine.shell.motion.VisualTier.LITE) {
                        memoryCache {
                            coil.memory.MemoryCache.Builder(this@JerocineApp)
                                .maxSizePercent(0.08)
                                .build()
                        }
                    }
                }
                .build()
        )
    }
}
