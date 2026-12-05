package com.jerocine.shell.router

import com.jerocine.shell.platform.KeyValueStore
import com.jerocine.shell.settings.ShellPrefs

/** 落盘的壳策略（M4 Task 24）。 */
data class ShellPolicy(val default: String = "auto", val nativePercent: Int = 0) {
    companion object {
        val Default = ShellPolicy()
    }
}

/**
 * 壳策略的持久化（读/写/清）——只通过 `KeyValueStore` 访问，不碰 Android API，可 JVM 单测。
 *
 * 写入方式：**逐键写**，不做整块覆盖。理由：prefs 是逐键独立存储，整块覆盖要先 clear 再写，
 * 会让并发读者看到「中间态缺键」；逐键写把半截窗口压到最小，且**最后写时间戳**，
 * 读方以时间戳缺失视为「没写过」→ 回默认。
 */
object ShellPolicyStore {

    private fun readString(store: KeyValueStore, key: String): String? = store.getString(key, null)

    /** 读：读不到 / 非法值一律回 [ShellPolicy.Default]，**不抛异常**（路由阶段抛异常等于必然崩启动）。 */
    fun load(store: KeyValueStore): ShellPolicy {
        val raw = readString(store, ShellPrefs.KEY_SHELL_DEFAULT)
        val def = when (raw) {
            "auto", "web", "native" -> raw
            else -> "auto"
        }
        val pct = readString(store, ShellPrefs.KEY_SHELL_NATIVE_PERCENT)?.toIntOrNull() ?: 0
        return ShellPolicy(def, pct.coerceIn(0, 100))
    }

    /** 写：逐键写；时间戳最后写。 */
    fun save(store: KeyValueStore, policy: ShellPolicy, ts: Long = System.currentTimeMillis()) {
        val def = when (policy.default) {
            "auto", "web", "native" -> policy.default
            else -> "auto"
        }
        store.putString(ShellPrefs.KEY_SHELL_DEFAULT, def)
        store.putString(ShellPrefs.KEY_SHELL_NATIVE_PERCENT, policy.nativePercent.coerceIn(0, 100).toString())
        store.putString(ShellPrefs.KEY_SHELL_POLICY_TS, ts.toString())
    }

    /** 清：逐键移除，回到「未写过」状态（下次 load 即默认）。 */
    fun clear(store: KeyValueStore) {
        store.remove(ShellPrefs.KEY_SHELL_DEFAULT)
        store.remove(ShellPrefs.KEY_SHELL_NATIVE_PERCENT)
        store.remove(ShellPrefs.KEY_SHELL_POLICY_TS)
    }
}
