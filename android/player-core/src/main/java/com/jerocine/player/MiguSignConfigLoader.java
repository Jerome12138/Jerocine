package com.jerocine.player;

import org.json.JSONObject;

/**
 * 拉取并应用服务器下发的咪咕签名配置（方案 C）。
 *
 * <p>签名在端侧本地算（{@link MiguSigner}），但常量由服务器
 * {@code GET /live/migu/sign-config} 下发。上游改常量时只改服务端，
 * 安卓下次拉配置即生效，不必更 APK。
 *
 * <p>进程内只拉一次（{@code loaded} 守卫）：配置变更极罕见，无需每进直播页都拉。
 * 拉取失败保留 {@link MiguSigner} 默认常量（当前已知可用），不抛异常、不阻断播放。
 *
 * <p>说明：本类的 HTTP 取数 + JSON 解析是薄层，仅在 Android 运行时执行（org.json 正常）；
 * 核心的「应用配置」逻辑抽成 {@link #applyConfig} 纯函数，可脱离 Android 单测。
 */
public final class MiguSignConfigLoader {

    private static volatile boolean loaded = false;

    private MiguSignConfigLoader() {}

    /**
     * 异步拉取配置并写入 {@link MiguSigner}。非阻塞，失败静默保留默认值。
     *
     * @param apiBase 到 /api/v1 的根（无尾斜杠）
     * @param fetcher 通用 GET（返回响应体字符串）
     */
    public static void fetchAsync(String apiBase, MiguResolver.Fetcher fetcher) {
        if (apiBase == null || apiBase.trim().isEmpty() || fetcher == null || loaded) {
            return;
        }
        String url = apiBase.trim() + "/live/migu/sign-config";
        Thread t = new Thread(() -> {
            try {
                String body = fetcher.get(url);
                if (body == null || body.isEmpty()) {
                    return;
                }
                JSONObject json = new JSONObject(body);
                applyConfig(json.optString("appVersion"),
                        json.optString("keyPrefix"),
                        json.optString("saltTail"));
                loaded = true;
            } catch (Exception e) {
                // 拉取/解析失败：保留默认常量，不抛（签名用默认值仍可工作）
            }
        }, "migu-sign-config");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 用下发的常量更新 {@link MiguSigner}。纯函数，可单测。
     *
     * <p>任一字段为空/非法则忽略该字段，保留原值（宁缺勿错：下发残缺配置不致签名全错）。
     */
    public static void applyConfig(String appVersion, String keyPrefix, String saltTail) {
        MiguSigner.updateConfig(appVersion, keyPrefix, saltTail);
    }

    /** 是否已成功拉取过配置（测试/日志用）。 */
    public static boolean isLoaded() {
        return loaded;
    }

    /** 测试用：重置守卫，允许重新拉取。 */
    static void resetForTest() {
        loaded = false;
    }
}
