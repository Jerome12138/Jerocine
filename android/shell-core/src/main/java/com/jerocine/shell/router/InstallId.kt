package com.jerocine.shell.router

/**
 * 安装 id 与分桶（M4 Task 24）。
 *
 * 分桶 = `fnv1a64(安装id) mod 100`，同一 id 恒定 —— 服务端按桶下发壳策略时，
 * 同一台设备每次冷启动必须落在同一桶，否则「这次原生、下次 Web」会造成体验抖动。
 */
object InstallId {

    private const val OFFSET = -3750763034362895579L // 0xcbf29ce484222325
    private const val PRIME = 1099511628211L

    /** FNV-1a 64 位。纯函数，可单测。 */
    fun fnv1a64(s: String): Long {
        var hash = OFFSET
        for (ch in s) {
            hash = hash xor ch.code.toLong()
            hash *= PRIME
        }
        return hash
    }

    /** 分桶值 0..99（负数取模后取绝对值再夹）。 */
    fun bucket(installId: String): Int {
        val v = fnv1a64(installId) % 100L
        return (if (v < 0) -v else v).toInt().coerceIn(0, 99)
    }
}
