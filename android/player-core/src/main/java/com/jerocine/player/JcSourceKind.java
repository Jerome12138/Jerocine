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
 *   <tr><td>{@code migu://123?f=flv|hls}</td><td>HLS</td><td>咪咕虚拟地址，**不按 f 参数**（见下）</td></tr>
 *   <tr><td>{@code migu://123}（无 f）</td><td>HLS</td><td>同上</td></tr>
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

        // 咪咕虚拟地址：migu://<pid>[?f=flv|hls]。
        //
        // **封装不按 f 参数判**：2026-12-04 起上游只回 m3u8，端侧一律按 HLS 播，
        // 地址里的 f= 是历史字段（服务端仍会拼 f=flv）。按它判会把 m3u8 喂给 FLV
        // 解封装器 —— 与 JcMediaSourceFactory 对 migu 恒用 HLS 工厂的做法保持一致，
        // 避免这里判出 PROGRESSIVE 而工厂走 HLS 的“两套判据互相矛盾”。
        if (startsWithIgnoreCase(s, "migu:")) {
            return Kind.HLS;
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

    private static String cutAt(String s, char c) {
        int i = s.indexOf(c);
        return i < 0 ? s : s.substring(0, i);
    }

    private static boolean startsWithIgnoreCase(String s, String prefix) {
        return s.length() >= prefix.length() && s.regionMatches(true, 0, prefix, 0, prefix.length());
    }
}
