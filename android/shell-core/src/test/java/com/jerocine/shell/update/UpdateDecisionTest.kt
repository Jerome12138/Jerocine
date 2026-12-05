package com.jerocine.shell.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun parsesLegacyResponseWithoutShellPolicy() {
        val legacy = """{"id":1,"channel":0,"versionCode":1138,"versionName":"1.1.0",
            "apkUrl":"https://x/a.apk","changelog":"c","force":false,
            "whitelist":[],"createdAt":1}""".trimIndent()
        val p = AppVersion.parse(legacy)
        assertNull("合法 JSON 不该为 null", null.takeIf { p == null })
        assertEquals(1138, p!!.versionCode)
        assertEquals("auto", p.shellPolicy.default) // 缺字段 → 缺省
        assertEquals(0, p.shellPolicy.nativePercent)
    }

    @Test
    fun parsesNewResponseWithShellPolicyAndUnknownFields() {
        val fresh = """{"id":1,"versionCode":1138,"apkUrl":"https://x/a.apk",
            "shellPolicy":{"default":"native","nativePercent":35},"futureField":1}""".trimIndent()
        val p = AppVersion.parse(fresh)
        assertEquals("native", p!!.shellPolicy.default)
        assertEquals(35, p.shellPolicy.nativePercent)
        // 归一化与夹值
        assertEquals("auto", ShellPolicy(default = "bogus", nativePercent = 150).normalized().default)
        assertEquals(100, ShellPolicy(default = "web", nativePercent = 150).normalized().nativePercent)
    }
}
