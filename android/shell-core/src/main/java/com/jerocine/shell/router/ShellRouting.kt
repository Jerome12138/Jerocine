package com.jerocine.shell.router

/** 路由目标。 */
enum class ShellRoute { WEB, NATIVE }

/** 决策结果 + 来源（诊断页要显示「生效策略 / 分桶值 / 策略来源」）。 */
data class RouteDecision(
    val route: ShellRoute,
    /** 一句话说明本决策由哪一级优先级决定，供诊断页展示 */
    val reason: String,
)

/**
 * 壳路由的四级优先级（M4 Task 24），纯函数：不读 prefs、不碰 Android API。
 *
 * 优先级（逐条对应规格 §5.7）：
 * 1. **用户显式** `web` / `native` → 尊重
 * 2. **设备跑不了 Web 壳** → 恒原生（与探针三条件一致，由调用方传 `deviceCanWeb`）
 * 3. **远端策略**：`web` → Web；`native` → 原生；`auto` / 缺失 → 按分桶
 * 4. **分桶**：`nativePercent` >= 100 → 全部原生；`bucket < nativePercent` → 原生；否则 Web
 */
object ShellRouting {

    fun decide(
        userMode: String,
        deviceCanWeb: Boolean,
        remoteDefault: String,
        nativePercent: Int,
        installId: String,
    ): RouteDecision {
        // ① 设备跑不了 —— **硬约束**：即使策略说 web / 用户显式 web，也必须原生
        if (!deviceCanWeb) {
            return RouteDecision(ShellRoute.NATIVE, "设备不满足 Web 壳条件")
        }
        // ② 用户显式
        when (userMode) {
            "web" -> return RouteDecision(ShellRoute.WEB, "用户显式 web")
            "native" -> return RouteDecision(ShellRoute.NATIVE, "用户显式 native")
        }
        // ③ 远端策略
        when (remoteDefault) {
            "web" -> return RouteDecision(ShellRoute.WEB, "远端 web")
            "native" -> return RouteDecision(ShellRoute.NATIVE, "远端 native")
        }
        // ④ 分桶（auto / 缺失都走这里）
        val pct = nativePercent.coerceIn(0, 100)
        if (pct >= 100) {
            return RouteDecision(ShellRoute.NATIVE, "分桶 nativePercent=100")
        }
        val bucket = InstallId.bucket(installId)
        return if (bucket < pct) {
            RouteDecision(ShellRoute.NATIVE, "分桶 $bucket < $pct")
        } else {
            RouteDecision(ShellRoute.WEB, "分桶 $bucket >= $pct")
        }
    }

    /**
     * 启动期决策：本地已有策略（时间戳存在）→ 直接用，不等待；
     * 从未拉过策略 → 最多等 [SHELL_POLICY_WAIT_MS]；超时（fetched 为 null）→ 走默认(auto,0)继续启动。
     *
     * 纯函数：把「等多久」留在调用方，这里只表达「有什么用什么」的语义，便于单测。
     */
    fun decideWithFallback(
        userMode: String,
        deviceCanWeb: Boolean,
        cached: ShellPolicy?,
        fetched: ShellPolicy?,
        installId: String,
    ): RouteDecision {
        val policy = cached ?: fetched ?: ShellPolicy.Default
        return decide(userMode, deviceCanWeb, policy.default, policy.nativePercent, installId)
    }
}


/** 启动期等待远端策略的上限（毫秒）。单点定义，不写在判断里。 */
const val SHELL_POLICY_WAIT_MS = 400L
