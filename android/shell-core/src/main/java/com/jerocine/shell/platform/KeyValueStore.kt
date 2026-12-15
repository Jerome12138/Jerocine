package com.jerocine.shell.platform

/**
 * 最小键值存储接口（规格 §5.4.3）。
 *
 * <p>存在的理由只有一条：`core` 的非 platform 部分**不许出现 `Context`**
 * （R4 `android.content.` 只准在 platform 包；R5 公开签名不得出现 `Context`）。
 * 于是 `TokenStore` / `LiveLastViewed` / `ServiceLocator` 收这个接口，
 * 真实 `SharedPreferences`（含加密回退）由 platform 包提供。
 *
 * <p>只暴露当前真实用到的三个操作 —— 不预留「以后可能要」的方法，
 * 以免把未验证的契约写进边界。
 */
interface KeyValueStore {

    /** 同 `SharedPreferences#getString(key, def)`。 */
    fun getString(key: String, def: String?): String?

    /** 写入并异步落盘（同 `edit().putString().apply()`）。 */
    fun putString(key: String, value: String?)

    /** 删除该键并异步落盘。 */
    fun remove(key: String)
}