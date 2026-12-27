package com.jerocine.shell.update

/**
 * 打开「安装未知应用」授权页（以及各级兜底设置页）的候选路线（2026-12-27）。
 *
 * 纯数据：只有 action 字面值与是否带 `package:` 数据，不引 android 依赖，便于纯 JVM 单测；
 * 真正的 `startActivity` 与逐条失败原因记录在 `ApkUpdater`（player-core）。
 *
 * ## 为什么不能只试一个动作
 *
 * 手机上的授权页由系统 Settings 提供（`Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES`），
 * 但 Android TV 上根本没有那个 Settings —— 页面归 TvSettings（`com.android.tv.settings`）管，
 * 而且厂商（TCL/雷鸟、小米等）裁剪程度各不相同：有的只实现 `MANAGE_UNKNOWN_APP_SOURCES`
 * 的其中一种形态，有的干脆一个都没有。
 * 之前只 try 一个动作、catch 吞掉异常，结果就是 2026-12-27 雷鸟电视上看到的「点去设置没反应」。
 *
 * 所以这里给出**按命中精度排序**的候选链，由 `ApkUpdater` 逐条尝试并记录每条失败原因：
 * 1. `MANAGE_UNKNOWN_APP_SOURCES` + `package:` —— 最准（直达本应用的开关）；
 * 2. `MANAGE_UNKNOWN_APP_SOURCES` 不带数据 —— TvSettings 有的只认不带 data 的形态；
 * 3. `APPLICATION_DETAILS_SETTINGS` + `package:` —— 应用详情页（部分系统把权限入口挂这里）；
 * 4. `MANAGE_APPLICATIONS_SETTINGS` —— 应用管理列表，用户自己点进本应用；
 * 5. `SECURITY_SETTINGS` —— 安全/限制（老 Android TV 的「未知来源」全局开关在这里）；
 * 6. `SETTINGS` —— 系统设置首页，兜底中的兜底（至少让用户进到设置里自己找）。
 */
data class SettingsRoute(
    /** 日志/返回值里的稳定标识（不是给用户看的） */
    val key: String,
    /** Intent action 字面值（即 `Settings.ACTION_*` 的值；不直接用 android 常量以免 API 26 才有的符号过不了 NewApi 守卫） */
    val action: String,
    /** 是否带 `package:<本应用包名>` 数据（只有按应用定权的页面才认这个 URI） */
    val packageScoped: Boolean,
)

object InstallPermissionNav {

    const val ACTION_MANAGE_UNKNOWN_APP_SOURCES = "android.settings.MANAGE_UNKNOWN_APP_SOURCES"
    const val ACTION_APPLICATION_DETAILS_SETTINGS = "android.settings.APPLICATION_DETAILS_SETTINGS"
    const val ACTION_MANAGE_APPLICATIONS_SETTINGS = "android.settings.MANAGE_APPLICATIONS_SETTINGS"
    const val ACTION_SECURITY_SETTINGS = "android.settings.SECURITY_SETTINGS"
    const val ACTION_SETTINGS = "android.settings.SETTINGS"

    /** 候选路线，顺序即优先级（越靠前越接近目标开关）。 */
    val routes: List<SettingsRoute> = listOf(
        SettingsRoute("unknown_sources_pkg", ACTION_MANAGE_UNKNOWN_APP_SOURCES, true),
        SettingsRoute("unknown_sources_all", ACTION_MANAGE_UNKNOWN_APP_SOURCES, false),
        SettingsRoute("app_details", ACTION_APPLICATION_DETAILS_SETTINGS, true),
        SettingsRoute("manage_apps", ACTION_MANAGE_APPLICATIONS_SETTINGS, false),
        SettingsRoute("security", ACTION_SECURITY_SETTINGS, false),
        SettingsRoute("settings", ACTION_SETTINGS, false),
    )

    /**
     * 按优先级返回候选路线。
     *
     * `minSdk` 以上（21）都返回全量：这些 action 都是**隐式 Intent**，系统没有对应页面时
     * `startActivity` 会抛 `ActivityNotFoundException`，由调用方记录并继续下一条 ——
     * 不需要也不应该按 API 版本预先筛（TV 上有没有，跟 API 版本无关）。
     */
    fun routesFor(): List<SettingsRoute> = routes
}

/** 一条路线的尝试结果：[ok]=true 带 [error]=null；失败带「异常类型: 消息」。 */
data class SettingsAttempt(val key: String, val ok: Boolean, val error: String? = null)

/** 多级兜底的最终结果（[openedKey] 非空 = 那条打开成功了）。 */
data class SettingsJumpOutcome(val openedKey: String?, val attempts: List<SettingsAttempt>) {
    val opened: Boolean get() = openedKey != null
}

object SettingsJump {

    /**
     * 按顺序尝试每条路线，**第一条成功即停**；失败的记下「异常类型 + 消息」并继续下一条。
     *
     * 纯函数：[start] 由调用方注入（负责真实 `startActivity`），方便 JVM 单测把
     * 「第一条崩了走第二条 / 全崩」这些分支真实跑一遍。
     */
    fun run(routes: List<SettingsRoute>, start: (SettingsRoute) -> Unit): SettingsJumpOutcome {
        val attempts = ArrayList<SettingsAttempt>(routes.size)
        for (route in routes) {
            try {
                start(route)
                attempts.add(SettingsAttempt(route.key, true))
                return SettingsJumpOutcome(route.key, attempts)
            } catch (e: Exception) {
                val msg = e.message
                val why = e.javaClass.simpleName + (if (msg.isNullOrEmpty()) "" else ": $msg")
                attempts.add(SettingsAttempt(route.key, false, why))
            }
        }
        return SettingsJumpOutcome(null, attempts)
    }
}