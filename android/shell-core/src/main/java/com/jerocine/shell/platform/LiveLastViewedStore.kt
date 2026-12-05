package com.jerocine.shell.platform

import android.content.Context

/**
 * 直播「最后观看」的 prefs 打开器（规格 §5.4.3「`jerocine_live` 打开器」）。
 *
 * <p>R6：文件名 `jerocine_live` 与键名 `last` 都没变 —— 它们仍只在
 * `LiveLastViewed` 里声明一次，本类只负责把 `Context` 换成 `KeyValueStore`。
 */
object LiveLastViewedStore {

    /** 与 `LiveLastViewed.PREF` 同值；这里只用作文档锚点，真值由调用方从 core 侧取。 */
    const val PREF_NAME = "jerocine_live"

    fun open(context: Context): KeyValueStore = SharedPrefsStore.plain(context, PREF_NAME)
}