package com.jerocine.player.data;

import java.net.URI;

/**
 * 服务器地址工具 —— **唯一一份**实现。
 *
 * 服务器地址的**唯一**归一实现：{@code normalize}（去空白 / 去尾斜杠）与 {@code hostOf}（取主机）。
 */
public final class ServerUrl {

    private ServerUrl() {}

    /**
     * 归一化用户填写的服务器地址：去首尾空白 + 去末尾斜杠。
     * 例：{@code " https://example.com/// "} → {@code "https://example.com"}
     */
    public static String normalize(String value) {
        if (value == null) return "";
        String s = value.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    /**
     * 从服务器地址里取出 host。用户可能填：
     *   https://jerocine.art  |  https://jerocine.art/  |  http://1.2.3.4:8080/x
     *   jerocine.art          |  1.2.3.4:8080          |  user@host:8080
     * 解析不出 host 时返回 null。
     */
    public static String hostOf(String serverUrl) {
        if (serverUrl == null) {
            return null;
        }
        String s = serverUrl.trim();
        if (s.isEmpty()) {
            return null;
        }
        // 标准形式(带 scheme)优先 —— URI 能正确剥掉端口与路径
        try {
            String h = URI.create(s).getHost();
            if (h != null && !h.isEmpty()) {
                return h;
            }
        } catch (IllegalArgumentException ignored) {
            // 落到下面的容错解析(无 scheme 的朴素写法会让 URI 解析抛错)
        }
        // 容错: 手工剥 userinfo / path / query / port
        String hostPort = s;
        int slash = hostPort.indexOf('/');
        if (slash >= 0) {
            hostPort = hostPort.substring(0, slash);
        }
        int query = hostPort.indexOf('?');
        if (query >= 0) {
            hostPort = hostPort.substring(0, query);
        }
        int at = hostPort.lastIndexOf('@');
        if (at >= 0) {
            hostPort = hostPort.substring(at + 1);
        }
        int colon = hostPort.lastIndexOf(':');
        if (colon >= 0) {
            hostPort = hostPort.substring(0, colon);
        }
        String host = hostPort.trim();
        return host.isEmpty() ? null : host;
    }
}
