package com.jerocine.app;

import android.content.Context;

import com.jerocine.shell.data.ServiceLocator;

/**
 * 登录 token 的写入口（M4 Task 23 解耦）。
 *
 * <p>为什么需要它：原先 `JerocineBridge` 直接调 `UpdateChecker.saveAuthToken`，
 * 而后者承担**两处写入**（缺一不可）：
 * <ol>
 *   <li>主路径：`ServiceLocator.saveToken` → 加密 prefs `jerocine_tv_auth_enc`（回退明文
 *       `jerocine_tv_auth`），键 `token`</li>
 *   <li>旧兼容位：明文 prefs `jerocine_update`，键 `auth_token`（老版本升级/回退时读这里）</li>
 * </ol>
 * 把这两处**逐行搬到这里**，调用点不再依赖 `UpdateChecker`，同时不丢任何一处写入。
 * 两个 prefs 名与键名均未改（R6 口径）。
 */
public final class AuthTokenCompat {

    /** 旧兼容位 prefs 文件名（与改造前一致，不得改）。 */
    private static final String PREFS = "jerocine_update";
    /** 旧兼容位键名（与改造前一致，不得改）。 */
    private static final String KEY_AUTH_TOKEN = "auth_token";

    private AuthTokenCompat() {
    }

    public static void saveAuthToken(Context ctx, String token) {
        // 1) 主路径：统一存储（加密 prefs，切壳模式不丢登录态）
        ServiceLocator.saveToken(token);
        // 2) 兼容旧位置（老版本升级 / 回退）
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_AUTH_TOKEN, token == null ? "" : token)
                .apply();
    }
}
