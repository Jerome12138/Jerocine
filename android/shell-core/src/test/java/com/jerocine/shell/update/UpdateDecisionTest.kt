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

    @Test
    fun parsesResponseWithUnknownFieldsIgnored() {
        // 2026-12-14：Web 壳删除后 `shellPolicy` 字段已从 AppVersion 移除。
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
