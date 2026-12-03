package com.jerocine.player;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.io.UnsupportedEncodingException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 咪咕 playurl 返回地址的 ddCalcu 扰码（纯函数，JVM 可测）。
 *
 * <p>上游给的地址带一串参数，其中 {@code puData} 需要按固定规则**打乱重排**后
 * 作为 {@code ddCalcu} 参数拼回去，否则 CDN 直接拒绝（表现为 403/空流）。
 * 规则（keys="cdabyzwxkl" 版本，2026-12-02 实测）：
 *
 * <pre>
 *   s = "2624"                       // 四个取样下标
 *   u = userid[2]        （缺省 'e'）
 *   l = timestamp[6]     （缺省 't'）
 *   c = ProgramID[2]     （缺省 'c'）
 *   f = Channel_ID[len-4]（缺省 'n'）
 *   从 puData 两端向中间交替取字符，并在第 1/2/3/4 步后各插入 u/l/c/f
 * </pre>
 *
 * <p>**纯函数 + 幂等保护**：已经带 ddCalcu 的地址原样返回，避免重复叠加。
 */
public final class MiguScrambler {

    /** 取样下标串（对应 userid/timestamp/ProgramID/Channel_ID 的取位）。 */
    static final String INDEXES = "2624";
    static final String DD_PARAM = "ddCalcu";

    private MiguScrambler() {}

    /**
     * 给 playurl 返回的地址追加 {@code ddCalcu} 参数。
     *
     * @param url 上游返回的绝对地址
     * @return 追加了 ddCalcu 的地址；无可扰码数据/已扰码过时原样返回
     */
    public static String scramble(String url) {
        if (url == null || url.isEmpty()) return url;
        int q = url.indexOf('?');
        if (q < 0) return url;

        String base = url.substring(0, q);
        String query = url.substring(q + 1);
        Map<String, String> params = parseQuery(query);
        if (params.containsKey(DD_PARAM)) return url; // 幂等

        String puData = params.get("puData");
        if (puData == null || puData.isEmpty()) return url; // 无需扰码

        String userid = orDefault(params.get("userid"), "eeeeeeeee");
        String timestamp = orDefault(params.get("timestamp"), "tttttttttttttt");
        String programId = orDefault(params.get("ProgramID"), "ccccccccc");
        String channelId = orDefault(params.get("Channel_ID"), "nnnnnnnnnnnnnnnn");

        char u = pick(userid, INDEXES.charAt(0), 'e');
        char l = pick(timestamp, INDEXES.charAt(1), 't');
        char c = pick(programId, INDEXES.charAt(2), 'c');
        // 第 4 位是「从末尾倒数」，与前三位的「正数第 N 位」不同（上游规则如此）
        char f = pickFromEnd(channelId, INDEXES.charAt(3), 'n');

        StringBuilder sb = new StringBuilder(puData.length() + 8);
        int p = 0;
        int len = puData.length();
        while (p * 2 < len) {
            sb.append(puData.charAt(len - p - 1));
            if (p < len - p - 1) sb.append(puData.charAt(p));
            if (p == 1) sb.append(u);
            if (p == 2) sb.append(l);
            if (p == 3) sb.append(c);
            if (p == 4) sb.append(f);
            p++;
        }
        return base + "?" + query + "&" + DD_PARAM + "=" + sb;
    }

    /** 正数第 idx 位（越界/空串回退默认字符）。 */
    private static char pick(String s, char idxChar, char fallback) {
        if (s == null || s.isEmpty()) return fallback;
        int i = idxChar - '0';
        if (i < 0 || i >= s.length()) return fallback;
        return s.charAt(i);
    }

    /** 倒数第 idx 位（越界/空串回退默认字符）。 */
    private static char pickFromEnd(String s, char idxChar, char fallback) {
        if (s == null || s.isEmpty()) return fallback;
        int i = idxChar - '0';
        int pos = s.length() - i;
        if (pos < 0 || pos >= s.length()) return fallback;
        return s.charAt(pos);
    }

    private static String orDefault(String v, String def) {
        return (v == null || v.isEmpty()) ? def : v;
    }

    /** 解析查询串（保留原始顺序；重复键取第一个）。 */
    static Map<String, String> parseQuery(String query) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String k = eq < 0 ? pair : pair.substring(0, eq);
            String v = eq < 0 ? "" : pair.substring(eq + 1);
            String dk = decode(k);
            if (!out.containsKey(dk)) {
                out.put(dk, decode(v));
            }
        }
        return out;
    }

    private static String decode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    /** 供测试/调用方拼 &sv=10004&ct=android 后缀用。 */
    public static String appendAndroidTail(String url) {
        if (url == null || url.isEmpty()) return url;
        String sep = url.contains("?") ? "&" : "?";
        return url + sep + "sv=10004&ct=android";
    }

    static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }
}
