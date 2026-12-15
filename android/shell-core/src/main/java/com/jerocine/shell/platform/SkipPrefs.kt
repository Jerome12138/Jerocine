package com.jerocine.shell.platform

import android.content.Context
import android.content.SharedPreferences
import com.jerocine.shell.settings.SkipPolicy

/**
 * 「自动连播 / 跳过片头尾全局默认」的本地存取（M6 Task 36 第二轮）。
 *
 * **存本地而不是服务端**：web 侧 `jc-skip-default` 也是 localStorage；服务端 `/me/skip-settings`
 * 只存单片（账号级），没有全局默认这一层。若这里改成读服务端，未登录用户就永远拿不到全局默认。
 *
 * 用 `SharedPreferences.getString`/`putString`（不是 `getBoolean`），因为口径是
 * 「只有显式 `"0"` 才是关」——`getBoolean` 分不出「没设过」和「设成 false」。
 */
class SkipPrefs(private val store: SharedPrefsStore) {

    /** 原始开关值；null = 从没设置过（按 [SkipPolicy.AUTO_NEXT_DEFAULT] 视为开） */
    fun autoNextRaw(): String? = store.getString(KEY_AUTO_NEXT, null)

    fun saveAutoNext(enabled: Boolean) {
        store.putString(KEY_AUTO_NEXT, if (enabled) "1" else "0")
    }

    fun globalIntroSec(): Int = SkipPolicy.clampSec(store.getString(KEY_INTRO, null)?.toIntOrNull() ?: SkipPolicy.DEFAULT_INTRO_SEC)

    fun globalOutroSec(): Int = SkipPolicy.clampSec(store.getString(KEY_OUTRO, null)?.toIntOrNull() ?: SkipPolicy.DEFAULT_OUTRO_SEC)

    /** 写入时夹值：负数/超大值不进本地（读侧也有 clamp，双保险） */
    fun saveGlobalSkip(introSec: Int, outroSec: Int) {
        store.putString(KEY_INTRO, SkipPolicy.clampSec(introSec).toString())
        store.putString(KEY_OUTRO, SkipPolicy.clampSec(outroSec).toString())
    }

    companion object {
        /** 与 web `jc-skip-default` 同一语义的分层（键名沿用安卓既有 `jc-` 前缀） */
        private const val KEY_AUTO_NEXT = "jc-auto-next"
        private const val KEY_INTRO = "jc-skip-default-intro"
        private const val KEY_OUTRO = "jc-skip-default-outro"
        private const val PREFS = "jerocine_prefs"

        fun open(context: Context): SkipPrefs {
            val sp: SharedPreferences =
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return SkipPrefs(SharedPrefsStore(sp))
        }
    }
}
