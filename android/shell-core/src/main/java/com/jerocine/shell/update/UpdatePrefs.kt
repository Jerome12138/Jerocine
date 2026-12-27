package com.jerocine.shell.update

import com.jerocine.shell.platform.KeyValueStore
import com.jerocine.shell.settings.ShellPrefs

/**
 * 自升级的本地记忆（2026-12-15）。
 *
 * 只存一件事：**用户点过「忽略此版本」的那个 versionCode**。
 * 存下来是为了「同一个版本别再每次启动都弹一次」，而不是取消更新能力 ——
 * 服务端一旦发更高的 versionCode，或者把它标成 force，都会重新提示
 * （判定顺序见 [UpdateDecider]：force 排在忽略之前，强制更新不受忽略影响）。
 *
 * 键名与 prefs 名一律走 `ShellPrefs`（键名漂移会造成"忽略名单静默失效"这类难查的 bug）。
 */
class UpdatePrefs(private val store: KeyValueStore) {

    /** 读忽略名单；0 = 没忽略过任何版本。 */
    fun ignoredVersionCode(): Long {
        val raw = store.getString(ShellPrefs.KEY_UPDATE_IGNORED_CODE, null) ?: return 0
        return raw.trim().toLongOrNull() ?: 0
    }

    /** 记下"这个版本我暂时不想升"。传 <=0 视为清除。 */
    fun setIgnoredVersionCode(code: Long) {
        if (code <= 0) {
            store.remove(ShellPrefs.KEY_UPDATE_IGNORED_CODE)
        } else {
            store.putString(ShellPrefs.KEY_UPDATE_IGNORED_CODE, code.toString())
        }
    }

    fun clearIgnored() = setIgnoredVersionCode(0)
}