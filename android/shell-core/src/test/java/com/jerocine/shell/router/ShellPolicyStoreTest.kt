package com.jerocine.shell.router

import com.jerocine.shell.platform.KeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Test

private class FakeStore : KeyValueStore {
    val map = mutableMapOf<String, String>()
    override fun getString(key: String, def: String?): String? = map[key] ?: def
    override fun putString(key: String, value: String?) {
        if (value == null) map.remove(key) else map[key] = value
    }
    override fun remove(key: String) { map.remove(key) }
}

/** 壳策略存储层（M4 Task 24）。 */
class ShellPolicyStoreTest {

    @Test
    fun notWrittenReturnsDefault() {
        val s = FakeStore()
        assertEquals(ShellPolicy("auto", 0), ShellPolicyStore.load(s))
    }

    @Test
    fun writeThenReadBack() {
        val s = FakeStore()
        ShellPolicyStore.save(s, ShellPolicy("native", 35), ts = 1000L)
        assertEquals(ShellPolicy("native", 35), ShellPolicyStore.load(s))
    }

    @Test
    fun invalidValueFallsBackToDefaultWithoutThrow() {
        val s = FakeStore()
        s.putString("jc-shell-default", "bogus")
        s.putString("jc-shell-native-percent", "999")
        assertEquals(ShellPolicy("auto", 100), ShellPolicyStore.load(s))
    }

    @Test
    fun clearReturnsToDefault() {
        val s = FakeStore()
        ShellPolicyStore.save(s, ShellPolicy("web", 10))
        ShellPolicyStore.clear(s)
        assertEquals(ShellPolicy("auto", 0), ShellPolicyStore.load(s))
    }
}
