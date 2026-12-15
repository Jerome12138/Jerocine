package com.jerocine.shell.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * /app/version/latest 的响应体（M4 Task 22）。
 *
 * 既有 9 个字段名与层级与服务端一致；`shellPolicy` 是**追加**字段，
 * 旧服务端不返回它时按缺省 auto/0 处理（不崩、不改既有语义）。
 */
@Serializable
data class AppVersion(
    @SerialName("id") val id: Long = 0,
    @SerialName("channel") val channel: Int = 0,
    @SerialName("versionCode") val versionCode: Long = 0,
    @SerialName("versionName") val versionName: String = "",
    @SerialName("apkUrl") val apkUrl: String = "",
    @SerialName("changelog") val changelog: String = "",
    @SerialName("force") val force: Boolean = false,
    @SerialName("whitelist") val whitelist: List<String> = emptyList(),
    @SerialName("createdAt") val createdAt: Long = 0,
    // 2026-12-14：`shellPolicy`（远端壳策略）字段随 Web 壳删除一并移除。
    // 服务端若仍下发该字段也无害：Json 配置了 ignoreUnknownKeys。
) {
    companion object {
        /** 解析入口：未知字段忽略（服务端加字段不炸客户端），缺失字段走缺省。 */
        val json: Json = Json { ignoreUnknownKeys = true }

        fun parse(raw: String): AppVersion? =
            runCatching { json.decodeFromString(serializer(), raw) }.getOrNull()
    }
}
