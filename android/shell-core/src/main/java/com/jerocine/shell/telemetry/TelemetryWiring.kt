package com.jerocine.shell.telemetry

/**
 * 遥测接线辅助（M5 Task 26）。
 *
 * 把「请求头取值」与「崩溃处理器只装一次」抽成纯函数，便于 JVM 单测，
 * 不必起 MockWebServer 也能断言实际值（真实请求由传输层按这两个函数取值）。
 */
object TelemetryWiring {

    /** 只允许这一种形态，禁止出现 java/ curl/ bot 等特征。 */
    fun userAgent(versionName: String, sdkInt: Int, model: String): String =
        "Jerocine-Android/" + versionName + " (Android " + sdkInt + "; " + model + ")"

    /** Origin 取站点地址的源（scheme://host[:port]），不带路径与查询。 */
    fun origin(siteUrl: String): String {
        val u = siteUrl.trim()
        val schemeEnd = u.indexOf("://")
        if (schemeEnd <= 0) return u
        val rest = u.substring(schemeEnd + 3)
        val slash = rest.indexOf('/')
        val hostPort = if (slash < 0) rest else rest.substring(0, slash)
        return u.substring(0, schemeEnd + 3) + hostPort
    }

    /**
     * 只装一次：开关关闭 → 不装（连崩溃处理器也不注册）；已装过 → 幂等返回 false。
     */
    fun installOnce(installed: MutableSet<String>, key: String, enabled: Boolean, install: () -> Unit): Boolean {
        if (!enabled) return false
        if (!installed.add(key)) return false
        install()
        return true
    }

    /** 请求体白名单外的字段名（序列化时不得出现）。 */
    val FORBIDDEN_FIELDS = listOf("token", "auth", "sign", "signature", "expires", "history", "favorites")

    /** 序列化文本是否含白名单外字段（true = 违规）。 */
    fun containsForbiddenField(json: String?): Boolean {
        if (json.isNullOrEmpty()) return false
        val lower = json.lowercase()
        return FORBIDDEN_FIELDS.any { lower.contains("\"" + it + "\"") || lower.contains("?" + it + "=") }
    }
}
