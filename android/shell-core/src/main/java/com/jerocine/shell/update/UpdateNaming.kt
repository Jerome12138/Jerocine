package com.jerocine.shell.update

/**
 * 安装包文件名（2026-12-15）。
 *
 * 为什么需要消毒：文件名里的版本名来自**服务端配置**，可能带 `/`、`:`、空格、
 * 中文标点甚至 `../` —— 直接拼进路径要么抛异常（`/` 会被当成子目录），
 * 要么把文件写到 `cache/updates` 之外。这里只保留 `[A-Za-z0-9._-]`，其余一律换成 `_`。
 *
 * 落盘位置由调用方决定（`cache/updates/`，因为 FileProvider 的 `update_apk` 路径就配在那里）。
 */
object UpdateNaming {

    private const val PREFIX = "Jerocine-"
    private const val SUFFIX = ".apk"

    fun apkFileName(versionName: String?): String = PREFIX + sanitize(versionName) + SUFFIX

    private fun sanitize(versionName: String?): String {
        val v = versionName?.trim().orEmpty()
        if (v.isEmpty()) return "latest"
        val sb = StringBuilder(v.length)
        for (c in v) {
            val ok = (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') || c == '.' || c == '-' || c == '_'
            sb.append(if (ok) c else '_')
        }
        val out = sb.toString()
        // 全是点/下划线这类"看着像文件名但没有信息量"的，退回 latest（避免生成 "Jerocine-....apk"）
        return if (out.any { it.isLetterOrDigit() }) out else "latest"
    }
}