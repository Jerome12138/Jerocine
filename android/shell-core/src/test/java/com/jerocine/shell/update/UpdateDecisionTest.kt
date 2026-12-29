package com.jerocine.shell.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 更新决策真值表（M4 Task 22）。纯函数，不依赖 Android/网络。 */
class UpdateDecisionTest {

    private fun v(
        code: Long,
        force: Boolean = false,
        apkUrl: String = "https://x/a.apk",
        name: String = "1.2.0",
    ) = AppVersion(versionCode = code, versionName = name, apkUrl = apkUrl, force = force)

    @Test
    fun equalVersionDoesNotPrompt() {
        assertFalse(UpdateDecider.decide(1234, v(1234), currentVersionName = "1.2.0").available)
    }

    @Test
    fun olderServerVersionDoesNotPrompt() {
        assertFalse(
            UpdateDecider.decide(1234, v(1100, name = "1.1.0"), currentVersionName = "1.2.0").available
        )
    }

    @Test
    fun newerVersionPromptsNotForced() {
        val d = UpdateDecider.decide(1234, v(1235, name = "1.2.1"), currentVersionName = "1.2.0")
        assertTrue(d.available)
        assertFalse(d.force)
    }

    @Test
    fun forcedVersionPromptsForcedAndBypassesIgnore() {
        val d = UpdateDecider.decide(
            1234,
            v(1235, force = true, name = "1.2.1"),
            ignoredVersionCode = 1235,
            currentVersionName = "1.2.0",
        )
        assertTrue(d.available)
        assertTrue(d.force)
    }

    @Test
    fun ignoredSameVersionSuppressed() {
        assertFalse(
            UpdateDecider.decide(
                1234,
                v(1235, name = "1.2.1"),
                ignoredVersionCode = 1235,
                currentVersionName = "1.2.0",
            ).available
        )
    }

    @Test
    fun manualCheckBypassesIgnore() {
        assertTrue(
            UpdateDecider.decide(
                1234,
                v(1235, name = "1.2.1"),
                ignoredVersionCode = 1235,
                manual = true,
                currentVersionName = "1.2.0",
            ).available
        )
    }

    @Test
    fun blankApkUrlDoesNotPrompt() {
        assertFalse(
            UpdateDecider.decide(1234, v(1235, apkUrl = "", name = "1.2.1"), currentVersionName = "1.2.0").available
        )
    }

    @Test
    fun nullVersionDoesNotPrompt() {
        assertFalse(UpdateDecider.decide(1234, null, currentVersionName = "1.2.0").available)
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
    fun unparsableCurrentVersionNameTreatedAsZero() {
        // 老包 versionName 为空 / 带后缀（解析不了）→ 前三段按 000，只剩构建号参与比较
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
    fun versionKeyPadsToFixedWidth() {
        // 定宽补齐：版本号前三段各 3 位 + 构建号 4 位 → 13 位定宽数字串（与 web versionKey / 后端 versionkey 同口径）
        assertEquals("0010020001234", VersionKey.of("1.2.0", 1234))
        assertEquals("0010020001234", VersionKey.of("1.2", 1234)) // 缺位补 0
        assertEquals("0010000000007", VersionKey.of("1", 7))
        assertEquals("0010020010009", VersionKey.of(" v1.2.1 ", 9))
        assertEquals("0000000001234", VersionKey.of("", 1234)) // 版本号解析不了 → 前三段 000
        assertEquals("0000000000005", VersionKey.of("1.2.0-beta", 5))
        assertEquals("0010020000009", VersionKey.of("1.2.0.5", 9)) // 超过 3 段只取前 3 段
        assertEquals(VersionKey.KEY_LEN, VersionKey.of("1.2.0", 1234).length)
    }

    @Test
    fun compareVersionByFixedWidthKey() {
        assertEquals(0, VersionKey.compareVersion("1.2.0", 1234, "1.2.0", 1234))
        assertEquals(-1, VersionKey.compareVersion("1.1.9", 9999, "1.2.0", 1000)) // 版本号小的更旧
        assertEquals(1, VersionKey.compareVersion("1.2.0", 1001, "1.2.0", 1000)) // 同版本号 → 比构建号
        assertEquals(1, VersionKey.compareVersion("1.10.0", 1, "1.9.9", 9999)) // 逐段比数字，不是字符串比
        assertEquals(-1, VersionKey.compareVersion("", 1000, "1.2.0", 1000)) // 没版本号 → 000
        // 溢出位宽（构建号 ≥ 10000）→ 退回逐段数字比，结论仍正确
        assertEquals(1, VersionKey.compareVersion("1.2.0", 12345, "1.2.0", 9999))
        assertEquals(-1, VersionKey.compareVersion("1.2.0", 12345, "1.3.0", 1))
        assertNull(VersionKey.parseName("abc"))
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

    @Test
    fun parsesMd5AndDefaultsToEmptyWhenAbsent() {
        // 2026-12-29：md5 是追加字段（安卓端复用已下载缓存包前校验）；老服务端不返回时按空串（= 未知）
        val withMd5 = """{"id":1,"versionCode":1235,"apkUrl":"https://x/a.apk","md5":"098f6bcd4621d373cade4e832627b4f6"}"""
        assertEquals("098f6bcd4621d373cade4e832627b4f6", AppVersion.parse(withMd5)!!.md5)
        val legacy = """{"id":1,"versionCode":1235,"apkUrl":"https://x/a.apk"}"""
        assertEquals("", AppVersion.parse(legacy)!!.md5)
    }
}
