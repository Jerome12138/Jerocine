package com.jerocine.shell.router

import com.jerocine.shell.platform.KeyValueStore
import com.jerocine.shell.settings.ShellPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeKv : KeyValueStore {
    val map = mutableMapOf<String, String>()
    override fun getString(key: String, def: String?): String? = map[key] ?: def
    override fun putString(key: String, value: String?) {
        if (value == null) map.remove(key) else map[key] = value
    }
    override fun remove(key: String) { map.remove(key) }
}

/** 远端策略落盘（M4 Task 24）：成功写入 / 失败静默保留旧值。 */
class ShellPolicyFetcherTest {

    @Test
    fun validJsonIsSavedWithTimestamp() {
        val kv = FakeKv()
        val ok = ShellPolicyFetcher.applyRaw(
            kv,
            """{"versionCode":1138,"shellPolicy":{"default":"native","nativePercent":35}}""",
            nowMs = 1234L,
        )
        assertTrue(ok)
        assertEquals(ShellPolicy("native", 35), ShellPolicyStore.load(kv))
        assertEquals("1234", kv.map[ShellPrefs.KEY_SHELL_POLICY_TS])
    }

    @Test
    fun invalidJsonKeepsOldValueSilently() {
        val kv = FakeKv()
        ShellPolicyStore.save(kv, ShellPolicy("web", 10), ts = 1L)
        val ok = ShellPolicyFetcher.applyRaw(kv, "{not json", nowMs = 99L)
        assertFalse(ok)
        assertEquals(ShellPolicy("web", 10), ShellPolicyStore.load(kv))
        assertEquals("1", kv.map[ShellPrefs.KEY_SHELL_POLICY_TS]) // 时间戳未被覆盖
    }
}
