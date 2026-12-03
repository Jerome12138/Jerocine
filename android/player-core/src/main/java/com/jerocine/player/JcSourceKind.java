package com.jerocine.player;

import java.util.Locale;

/**
 * 媒体源类型判定（纯函数，无 Android 依赖，JVM 可测）。
 *
 * <p>FLV 阶段 0 的分派判据。**判据以「路径后缀」为主，不做内容嗅探**：
 * 现网 IPTV 源里有大量「无后缀但返回 m3u8」的地址，改成嗅探会把它们全部打断。
 * 无后缀 / 不可判别一律按 HLS（宁可错杀，不可破坏现有源）；真·无后缀 FLV 由
 * 播放错误路径的「一次性降级」兜底。
 *
 * <table>
 *   <tr><th>输入</th><th>结果</th><th>说明</th></tr>
 *   <tr><td>{@code migu://123?f=flv}</td><td>PROGRESSIVE</td><td>咪咕虚拟地址，按 f 参数</td></tr>
 *   <tr><td>{@code migu://123}（无 f）</td><td>PROGRESSIVE</td><td>缺省 FLV（解决他人编的服务端拼参遗漏）</td></tr>
 *   <tr><td>路径后缀 .flv/.ts/.mp4/.mkv/.m4a</td><td>PROGRESSIVE</td><td>容器直连</td></tr>
 *   <tr><td>路径后缀 .m3u8</td><td>HLS</td><td>现状</td></tr>
 *   <tr><td>无后缀 / 其它后缀 / 空</td><td>HLS</td><td>现状不变（关键）</td></tr>
 * </table>
 *
 * <p>查询串与 fragment 不参与后缀判定：{@code http://x/y.flv?token=1} 仍是 FLV，
 * {@code http://x/y?u=a.flv} 仍是无后缀（按 HLS）。
 */
public final class JcSourceKind {

    /** 媒体源类型。 */
    public enum Kind {
        /** HLS（m3u8）—— 现状链路：清单免缓存 + 分片 SimpleCache + 广告过滤解析器。 */
        HLS,
        /** 渐进式（FLV/TS/MP4/MKV/M4A 等容器直连）—— 纯 OkHttp，不入缓存。 */
        PROGRESSIVE
    }

    private JcSourceKind() {}

    /**
     * 判定媒体源类型。
     *
     * @param uri 媒体地址（可为 null/空）
     * @return 类型；不可判别一律 HLS
     */
    public static Kind decide(String uri) {
        if (uri == null) return Kind.HLS;
        String s = uri.trim();
        if (s.isEmpty()) return Kind.HLS;

        // 咪咕虚拟地址：migu://<pid>[?f=flv|hls]。防大小写与畸形串。
        if (startsWithIgnoreCase(s, "migu:")) {
            return "hls".equalsIgnoreCase(queryParam(s, "f")) ? Kind.HLS : Kind.PROGRESSIVE;
        }

        String ext = extensionOf(s);
        if (ext.isEmpty()) return Kind.HLS;

        switch (ext) {
            case "flv":
            case "ts":
            case "mp4":
            case "mkv":
            case "m4a":
                return Kind.PROGRESSIVE;
            case "m3u8":
            default:
                return Kind.HLS;
        }
    }

    /**
     * 取路径末段的小写扩展名（不含点）；无扩展名返回空串。
     *
     * <p>先砍 fragment 再砍 query（fragment 里也可能有 {@code ?}），只看路径部分。
     */
    static String extensionOf(String uri) {
        String s = cutAt(uri, '#');
        s = cutAt(s, '?');
        int slash = s.lastIndexOf('/');
        int dot = s.lastIndexOf('.');
        if (dot < 0 || dot < slash) return "";           // 无点，或点在路径分隔符之前（如 /a.b/c）
        if (dot == s.length() - 1) return "";            // 末尾是点
        return s.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** 取查询参数值（不处理 URL 解码：这里只需区分 flv/hls 两个字面量）。 */
    static String queryParam(String uri, String name) {
        int q = uri.indexOf('?');
        if (q < 0 || q == uri.length() - 1) return "";
        String query = cutAt(uri.substring(q + 1), '#');
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            if (pair.substring(0, eq).equalsIgnoreCase(name)) {
                return pair.substring(eq + 1);
            }
        }
        return "";
    }

    private static String cutAt(String s, char c) {
        int i = s.indexOf(c);
        return i < 0 ? s : s.substring(0, i);
    }

    private static boolean startsWithIgnoreCase(String s, String prefix) {
        return s.length() >= prefix.length() && s.regionMatches(true, 0, prefix, 0, prefix.length());
    }
}
