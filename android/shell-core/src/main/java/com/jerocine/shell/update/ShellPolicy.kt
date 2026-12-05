package com.jerocine.shell.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 服务端下发的壳灰度策略（M4 Task 22，对应 /app/version/latest 的 shellPolicy）。
 *
 * 缺省值 = auto + 0，即「与改造前行为一致」——**旧响应不带该字段时不得崩**。
 */
@Serializable
data class ShellPolicy(
    @SerialName("default") val default: String = DEFAULT_AUTO,
    @SerialName("nativePercent") val nativePercent: Int = 0,
) {
    companion object {
        const val DEFAULT_AUTO = "auto"
        val Auto = ShellPolicy()
    }

    /** 归一化：未知/空串按 auto；百分比夹到 0..100。与服务端同口径。 */
    fun normalized(): ShellPolicy {
        val d = when (default) {
            "auto", "web", "native" -> default
            else -> DEFAULT_AUTO
        }
        return ShellPolicy(d, nativePercent.coerceIn(0, 100))
    }
}
