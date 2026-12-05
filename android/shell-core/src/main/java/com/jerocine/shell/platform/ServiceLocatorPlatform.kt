package com.jerocine.shell.platform

import android.content.Context
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.settings.ShellPrefs

/**
 * `ServiceLocator.init` 的 `Context` 便捷入口（规格 §5.4.3）。
 *
 * <p>core 侧 `ServiceLocator.init` 只收 `KeyValueStore`（R4/R5：不持有 `Context`）；
 * 真正的 `Context` 只在本包出现一次，由这里装配两个存储后转交：
 * - 登录态：`EncryptedPrefsFactory.create(...)`，**加密名 / 明文回退名与改造前一致（R6）**
 * - 壳层共享 prefs：`SharedPrefsStore.plain(context, ShellPrefs.NAME)`
 */
object ServiceLocatorPlatform {

    fun init(context: Context, injectedApiBase: String = "", injectedWebBase: String = "") {
        val app = context.applicationContext
        ServiceLocator.init(
            store = EncryptedPrefsFactory.create(app, "jerocine_tv_auth_enc", "jerocine_tv_auth"),
            shellPrefs = SharedPrefsStore.plain(app, ShellPrefs.NAME),
            injectedApiBase = injectedApiBase,
            injectedWebBase = injectedWebBase,
        )
    }
}