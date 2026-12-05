package com.jerocine.shell.platform

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * 加密 prefs 的创建工厂（规格 §5.4.3）。
 *
 * <p>**逻辑逐行搬自原 `TokenStore.kt:18-31`，未做任何改写**：
 * 优先 `EncryptedSharedPreferences`（AndroidKeyStore，API 23+）；
 * `runCatching` 失败（API 21-22 / 部分魔改 ROM 无 KeyStore）时回退明文 `SharedPreferences`。
 *
 * <p>R6（用户数据兼容）：文件名必须与改造前完全一致 ——
 * 加密名 `jerocine_tv_auth_enc`、明文回退名 `jerocine_tv_auth`。调用方传入，本类不写死。
 */
object EncryptedPrefsFactory {

    /**
     * @param encryptedName        加密 prefs 文件名（R6：`jerocine_tv_auth_enc`）
     * @param plaintextFallbackName 回退明文文件名（R6：`jerocine_tv_auth`）
     */
    fun create(context: Context, encryptedName: String, plaintextFallbackName: String): KeyValueStore {
        val app = context.applicationContext
        val sp: SharedPreferences = runCatching {
            val masterKey = MasterKey.Builder(app)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                app,
                encryptedName,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            ) as SharedPreferences
        }.getOrElse {
            // 回退：老设备 / 无 KeyStore 时用明文，避免崩溃
            app.getSharedPreferences(plaintextFallbackName, Context.MODE_PRIVATE)
        }
        return SharedPrefsStore(sp)
    }
}