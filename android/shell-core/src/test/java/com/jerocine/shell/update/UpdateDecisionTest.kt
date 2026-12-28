package com.jerocine.shell.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 更新决策真值表（M4 Task 22）。纯函数，不依赖 Android/网络。 */
class UpdateDecisionTest {

    private fun v(code: Long, force: Boolean = false, apkUrl: String = "https://x/a.apk") =
        AppVersion(versionCode = code, versionName = "1.1.$code", apkUrl = apkUrl, force = force)

    @Test
    fun equalVersionDoesNotPrompt() {
        assertFalse(UpdateDecider.decide(1137, v(1137)).available)
    }

    @Test
    fun olderServerVersionDoesNotPrompt() {
        assertFalse(UpdateDecider.decide(1137, v(1100)).available)
    }

    @Test
    fun newerVersionPromptsNotForced() {
        val d = UpdateDecider.decide(1137, v(1138))
        assertTrue(d.available)
        assertFalse(d.force)
    }

    @Test
    fun forcedVersionPromptsForcedAndBypassesIgnore() {
        val d = UpdateDecider.decide(1137, v(1138, force = true), ignoredVersionCode = 1138)
        assertTrue(d.available)
        assertTrue(d.force)
    }

    @Test
    fun ignoredSameVersionSuppressed() {
        assertFalse(UpdateDecider.decide(1137, v(1138), ignoredVersionCode = 1138).available)
    }

    @Test
    fun manualCheckBypassesIgnore() {
        assertTrue(UpdateDecider.decide(1137, v(1138), ignoredVersionCode = 1138, manual = true).available)
    }

    @Test
    fun blankApkUrlDoesNotPrompt() {
        assertFalse(UpdateDecider.decide(1137, v(1138, apkUrl = "")).available)
    }

    @Test
    fun nullVersionDoesNotPrompt() {
        assertFalse(UpdateDecider.decide(1137, null).available)
    }

    // ---- 2026-12-28：版本号 + 构建号一起判 ----

    @Test
    fun sameCodeButHigherVersionNamePrompts() {
        // 构建号相同、版本号更大（服务端异常数据 / 手动改过版本号）—— 算新版本
        val d = UpdateDecider.decide(
            1137,
            AppVersion(versionCode = 1137, versionName = "1.2.1", apkUrl = "https://x/a.apk"),
            currentVersionName = "1.2.0",
        )
        assertTrue(d.available)
    }

    @Test
    fun higherCodeButLowerVersionNameDoesNotPrompt() {
        // 版本号更小就不算新版本（不给用户"降级更新"）
        val d = UpdateDecider.decide(
            1137,
            AppVersion(versionCode = 1200, versionName = "1.1.9", apkUrl = "https://x/a.apk"),
            currentVersionName = "1.2.0",
        )
        assertFalse(d.available)
    }

    @Test
    fun sameVersionNameFallsBackToCode() {
        // 版本号相同 → 看构建号
        val newer = UpdateDecider.decide(
            1137,
            AppVersion(versionCode = 1138, versionName = "1.2.0", apkUrl = "https://x/a.apk"),
            currentVersionName = "1.2.0",
        )
        assertTrue(newer.available)
        val same = UpdateDecider.decide(
            1137,
            AppVersion(versionCode = 1137, versionName = "1.2.0", apkUrl = "https://x/a.apk"),
            currentVersionName = "1.2.0",
        )
        assertFalse(same.available)
    }

    @Test
    fun unparsableCurrentVersionNameFallsBackToCode() {
        // 老包 versionName 为空 / 带后缀（解析不了）→ 退回只看构建号
        val d = UpdateDecider.decide(
            1137,
            AppVersion(versionCode = 1138, versionName = "1.2.0", apkUrl = "https://x/a.apk"),
            currentVersionName = "",
        )
        assertTrue(d.available)
        val d2 = UpdateDecider.decide(
            1137,
            AppVersion(versionCode = 1138, versionName = "1.2.0", apkUrl = "https://x/a.apk"),
            currentVersionName = "1.2.0-debug",
        )
        assertTrue(d2.available)
    }

    @Test
    fun compareVersionNamesSameAsWeb() {
        // 与 web compareVersionNames 同口径：缺位按 0、允许 v 前缀、解析不了返回 null
        assertEquals(0, UpdateDecider.compareVersionNames("1.2", "1.2.0"))
        assertEquals(-1, UpdateDecider.compareVersionNames("1.1.9", "1.2.0"))
        assertEquals(1, UpdateDecider.compareVersionNames("1.10.0", "1.9.9"))
        assertEquals(-1, UpdateDecider.compareVersionNames("v1.0.0", "1.0.1"))
        assertNull(UpdateDecider.compareVersionNames("abc", "1.2.0"))
        assertNull(UpdateDecider.compareVersionNames("1.2.0", ""))
    }

    @Test
    fun parsesResponseWithUnknownFieldsIgnored() {
        // `shellPolicy` 字段已从 AppVersion 移除。
        // 这里保留一条「老响应带 shellPolicy」的回归：服务端可能还在下发，客户端必须当未知字段忽略。
        val legacy = """{"id":1,"channel":0,"versionCode":1138,"versionName":"1.1.0",
            "apkUrl":"https://x/a.apk","changelog":"c","force":false,
            "whitelist":[],"createdAt":1,
            "shellPolicy":{"default":"native","nativePercent":35}}""".trimIndent()
        val p = AppVersion.parse(legacy)
        assertNotNull("合法 JSON 不该为 null", p)
        assertEquals(1138, p!!.versionCode)
        assertEquals(1L, p.createdAt)
    }

    @Test
    fun parsesResponseWithFutureFields() {
        val fresh = """{"id":1,"versionCode":1138,"apkUrl":"https://x/a.apk","futureField":1}""".trimIndent()
        val p = AppVersion.parse(fresh)
        assertEquals(1138, p!!.versionCode)
    }
}
