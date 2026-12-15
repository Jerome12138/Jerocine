package com.jerocine.shell.platform

import android.content.Context
import android.content.SharedPreferences

/**
 * `KeyValueStore` 的 `SharedPreferences` 实现（规格 §5.4.3「`platform` 包」）。
 *
 * <p>行为与原来直接用 `SharedPreferences` 逐值等价：
 * `getString(key, def)` 原样转发；写入走 `edit().putString(...).apply()`，
 * `remove` 走 `edit().remove(...).apply()` —— 全部异步落盘，与改造前一致。
 */
class SharedPrefsStore(private val sp: SharedPreferences) : KeyValueStore {

    override fun getString(key: String, def: String?): String? = sp.getString(key, def)

    override fun putString(key: String, value: String?) {
        sp.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        sp.edit().remove(key).apply()
    }

    companion object {
        /** 明文 prefs 打开器（文件名由调用方给，**R6 口径不变**）。 */
        fun plain(context: Context, fileName: String): KeyValueStore =
            SharedPrefsStore(context.getSharedPreferences(fileName, Context.MODE_PRIVATE))
    }
}