package com.jerocine.shell.telemetry

/**
 * 崩溃/诊断文本脱敏（M5 Task 26）。
 *
 * 真实会踩的点：播放器异常常把**整条带签名的播放地址**塞进 message，
 * 里面有 token / sign / expires 等参数。
 * 规则：文本里每个 http(s) URL，只保留 scheme + host + path，
 * query 中敏感参数值替换为 ***，其它参数保留键名但值也打码（宁可少信息，不泄露签名）。
 */
object CrashSanitizer {

    private val URL = Regex("""https?://[^\s"'<>]+""")
    private val SENSITIVE = listOf("token", "sign", "sig", "key", "auth", "expires", "secret", "password")

    /** 单条 URL 脱敏。 */
    fun sanitizeUrl(url: String): String {
        val q = url.indexOf('?')
        if (q < 0) return url
        val head = url.substring(0, q)
        val query = url.substring(q + 1)
        val masked = query.split('&').joinToString("&") { pair ->
            val eq = pair.indexOf('=')
            if (eq <= 0) pair else {
                val name = pair.substring(0, eq)
                // 参数名保留，值一律打码（宁可少信息，不泄签名）
                name + "=***"
            }
        }
        return "$head?$masked"
    }

    /** 文本中所有 URL 脱敏。 */
    fun sanitize(text: String?): String =
        if (text.isNullOrEmpty()) "" else URL.replace(text) { m -> sanitizeUrl(m.value) }
}
