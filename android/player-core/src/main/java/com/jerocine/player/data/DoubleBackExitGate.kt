package com.jerocine.player.data

/**
 * 双击返回退出的确认窗口(纯逻辑 —— 组件化二期 A4 自 tvshell 下沉到公共层)。
 *
 * 用法: 第一次按返回 → [shouldExit] 返回 false(调用方提示"再按一次退出");
 * 窗口期内再按 → 返回 true(调用方退出)。退出后窗口自动清零。
 * 页面栈变化时调用 [reset] 取消未决窗口(原生壳 fragment backstack 变化 reset),
 * 避免跨页面误触退出。
 *
 * 窗口固定 2 秒：只用于"确认这一下是故意连按"，
 * 不承担"读提示"的时间 —— 用户要求的是"焦点不在导航栏时先回导航栏，
 * 回导航栏之后两次按键退出"（见 NativeShellActivity 的返回阶梯），
 * 阶梯每一步各自独立，不靠拉长窗口掩盖。
 */
class DoubleBackExitGate(
    private val intervalMs: Long = 2_000L,
) {
    private var firstPressAt: Long? = null

    fun shouldExit(nowMs: Long): Boolean {
        val previous = firstPressAt
        if (previous != null && nowMs - previous in 0..intervalMs) {
            firstPressAt = null
            return true
        }
        firstPressAt = nowMs
        return false
    }

    fun reset() {
        firstPressAt = null
    }
}
