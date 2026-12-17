package com.jerocine.player;

import org.json.JSONObject;

/**
 * 拉取并应用服务器下发的咪咕签名配置（方案 C 形态 1）。
 *
 * <p>签名在端侧本地算（{@link MiguSigner}），算法模板与常量由服务器
 * {@code GET /live/migu/sign-config} 下发。上游改常量或取值结构时只改服务端，
 * 安卓下次拉配置即生效，不必更 APK。
 *
 * <p>进程内只拉一次（{@code loaded} 守卫）：配置变更极罕见，无需每进直播页都拉。
 * 拉取失败保留 {@link MiguSigner} 默认值（当前已知可用），不抛异常、不阻断播放。
 *
 * <p>说明：本类的 HTTP 取数 + JSON 解析是薄层，仅在 Android 运行时执行（org.json 正常）；
 * 核心的「应用配置」逻辑抽成 {@link #applyConfig} 纯函数，可脱离 Android 单测。
 */
public final class MiguSignConfigLoader {

    private static volatile boolean loaded = false;

    private MiguSignConfigLoader() {}

    /**
     * 异步拉取配置并写入 {@link MiguSigner}（进程内只拉一次）。
     *
     * @param apiBase  服务器接口根（到 /api/v1，无尾斜杠）
     * @param fetcher  取文本的 HTTP 实现（复用播放器的 OkHttp 连接池）
     */
    public static void fetchAsync(final String apiBase, final MiguResolver.Fetcher fetcher) {
        if (apiBase == null || apiBase.trim().isEmpty() || fetcher == null || loaded) {
            return;
        }
        Thread t = new Thread(() -> {
            try {
                String url = apiBase.replaceAll("/+$", "")
                        + "/live/migu/sign-config";
                String body = fetcher.get(url);
                if (body == null || body.isEmpty()) return;
                JSONObject json = new JSONObject(body);
                JSONObject algo = json.optJSONObject("algorithm");
                JSONObject constants = json.optJSONObject("constants");
                applyConfig(
                        json.optString("version", ""),
                        algo != null ? algo.optString("inner", "") : "",
                        algo != null ? algo.optString("outer", "") : "",
                        constants != null ? constants.optString("appVersion", "") : "",
                        constants != null ? constants.optString("keyPrefix", "") : "",
                        constants != null ? constants.optString("saltTail", "") : "");
                // 成功拉取并应用后置 loaded，本进程不再重复拉取
                loaded = true;
            } catch (Exception e) {
                // 拉取/解析失败：保留默认常量，不抛（签名用默认值仍可工作）。
                // **不置 loaded**：失败可能是网络抖动/服务端临时不可达，允许下次进入重试，
                // 避免一次失败导致整个进程生命周期内配置无法更新。
            }
        }, "migu-sign-config");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 应用配置（纯函数，可脱离 Android 单测）。
     *
     * <p>字段残缺/为空则忽略该字段，保留 {@link MiguSigner} 原值（宁缺勿错）。
     * 版本门控在 {@link MiguSigner#updateConfig} 内处理：超出支持上限时不应用模板，
     * {@link MiguSigner#sign} 会抛 NeedUpgradeException。
     *
     * @param version     算法结构版本号
     * @param inner       内层哈希表达式
     * @param outer       外层哈希表达式
     * @param appVersion  客户端版本号常量
     * @param keyPrefix   哈希固定前缀常量
     * @param saltTail    salt 固定后两位
     */
    public static void applyConfig(
            String version, String inner, String outer,
            String appVersion, String keyPrefix, String saltTail) {
        MiguSigner.updateConfig(version, inner, outer, appVersion, keyPrefix, saltTail);
    }
}
