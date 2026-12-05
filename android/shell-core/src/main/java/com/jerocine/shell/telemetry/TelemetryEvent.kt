package com.jerocine.shell.telemetry

/**
 * 遥测事件（M5 Task 25）。
 *
 * 字段白名单（只有这些，**禁止** token / 带签名参数的 URL / 用户历史）：
 *  - category / path / label / value / duration / clientTs / sessionId / extra
 *  - action / type / platform / appVersion 一律并进 extra（不占顶层）
 *
 * 列宽截断：category 64、path 255、label 255、sessionId 64。
 */
data class TelemetryEvent(
    val category: String,
    val path: String = "",
    val label: String = "",
    val value: Double = 0.0,
    val duration: Long = 0L,
    val clientTs: Long = System.currentTimeMillis(),
    val sessionId: String = "",
    val extra: Map<String, String> = emptyMap(),
    /** 同一事件用于「每安装每本地日启动只报一次」去重。 */
    val dailyKey: String = "",
) {
    companion object {
        const val CATEGORY_MAX = 64
        const val PATH_MAX = 255
        const val LABEL_MAX = 255
        const val SESSION_MAX = 64

        fun truncate(s: String?, max: Int): String =
            if (s == null) "" else if (s.length <= max) s else s.substring(0, max)
    }

    /** 规范化：白名单外的字段不进来；各列按宽度截断。 */
    fun normalized(): TelemetryEvent = TelemetryEvent(
        category = truncate(category, CATEGORY_MAX),
        path = truncate(path, PATH_MAX),
        label = truncate(label, LABEL_MAX),
        value = value,
        duration = duration,
        clientTs = clientTs,
        sessionId = truncate(sessionId, SESSION_MAX),
        extra = extra,
        dailyKey = dailyKey,
    )
}
