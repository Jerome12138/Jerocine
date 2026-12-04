package com.jerocine.player;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * 咪咕 playurl 返回地址的 {@code ddCalcu} 参数（纯函数，JVM 可测）。
 *
 * <p>上游给的地址带一串参数，其中 {@code puData} 需要按固定规则**重排**后作为
 * {@code ddCalcu} 拼回去，否则 CDN 直接拒绝（表现为 {@code 661}/空流）。
 *
 * <p>算法版本（2026-12-04 实测可用，来源 wjjxqx/migu-live-source 的 android 变体）：
 *
 * <pre>
 *   keys = "cdabyzwxkl"                 // 取值表
 *   p = 1 插 'v'（= words[0]，标清固定 'v'）
 *   p = 2 插 keys[日期第 3 位]            // 日期 yyyyMMdd，如 "20261204" → '2' → 'a'
 *   p = 3 插 keys[ProgramID[6]]
 *   p = 4 插 'a'（= words[3]）
 *   主体：从 puData 两端向中间交替取字符（末尾→开头→倒数第二→第二个…）
 * </pre>
 *
 * <p><b>不要再换回「从 userid/timestamp 取 4 个字符」那套</b>：那是 2026-11-24 之前的
 * 旧变体，现在算出来一定是 {@code 661}。老实现（INDEXES="2624"）已随本版删除。
 *
 * <p>**纯函数 + 幂等保护**：已经带 ddCalcu 的地址原样返回，避免重复叠加。
 */
public final class MiguScrambler {

    /** 取值表（p=2/p=3 的插入位用）。 */
    static final String KEYS = "cdabyzwxkl";
    static final String DD_PARAM = "ddCalcu";
    /** p=1 的插入词（标清固定，与上游 android 端一致）。 */
    static final char WORD_HEAD = 'v';
    /** p=4 的插入词。 */
    static final char WORD_TAIL = 'a';
    /** ProgramID 的取样下标。 */
    static final int PROGRAM_INDEX = 6;
    /**
     * 日期取样下标：**第 3 位**（旧版 720P 链路的变体）。
     * 注意不是第 1 位——参考实现里 `getddCalcu`（新版）用 [0]、`getddCalcu720p`（旧版）用 [2]，
     * 我们整条链路都走旧版客户端（为了 720P），所以这里跟旧版。
     * 2026 年内两位都是 '2'，算出来一样，别据此认为两者等价。
     */
    static final int DATE_INDEX = 2;
    /**
     * 日期时区固定东八区：日期首位参与算法，若跟随设备时区，跨零点/时区错设会算出
     * 整串错的 ddCalcu（表现是全频道 661，且看不出原因）。
     */
    static final TimeZone DATE_TZ = TimeZone.getTimeZone("Asia/Shanghai");

    private MiguScrambler() {}

    /**
     * 给 playurl 返回的地址追加 {@code ddCalcu} 参数（本机当前时间参与计算）。
     *
     * @param url 上游返回的绝对地址
     * @return 追加了 ddCalcu 的地址；无可扰码数据 / 已扰码过时原样返回
     */
    public static String scramble(String url) {
        return scramble(url, System.currentTimeMillis());
    }

    /** 同上，但显式给定时间（单测固定日期用）。 */
    static String scramble(String url, long nowMs) {
        if (url == null || url.isEmpty()) return url;
        int q = url.indexOf('?');
        if (q < 0) return url;

        String base = url.substring(0, q);
        String query = url.substring(q + 1);
        Map<String, String> params = parseQuery(query);
        if (params.containsKey(DD_PARAM)) return url; // 幂等

        String puData = params.get("puData");
        String programId = params.get("ProgramID");
        if (puData == null || puData.isEmpty()) return url; // 无需扰码
        if (programId == null || programId.length() <= PROGRAM_INDEX) return url;

        String dd = compute(puData, programId, nowMs);
        if (dd.isEmpty()) return url;
        return base + "?" + query + "&" + DD_PARAM + "=" + dd;
    }

    /**
     * 计算 ddCalcu 串（纯函数）。
     *
     * @param puData    上游 32 位十六进制串
     * @param programId 频道号（取第 7 位做 keys 下标）
     * @param nowMs     参与取日期的时间戳
     */
    static String compute(String puData, String programId, long nowMs) {
        if (puData == null || puData.isEmpty()) return "";
        if (programId == null || programId.length() <= PROGRAM_INDEX) return "";

        char dateChar = KEYS.charAt(digitOf(dateString(nowMs).charAt(DATE_INDEX)));
        char progChar = KEYS.charAt(digitOf(programId.charAt(PROGRAM_INDEX)));

        StringBuilder sb = new StringBuilder(puData.length() + 4);
        int p = 0;
        int len = puData.length();
        while (p * 2 < len) {
            sb.append(puData.charAt(len - p - 1));
            if (p < len - p - 1) sb.append(puData.charAt(p));
            if (p == 1) sb.append(WORD_HEAD);
            if (p == 2) sb.append(dateChar);
            if (p == 3) sb.append(progChar);
            if (p == 4) sb.append(WORD_TAIL);
            p++;
        }
        return sb.toString();
    }

    /** 字符转 0-9 下标（非数字按 0，与上游 intval 行为一致）。 */
    private static int digitOf(char c) {
        return (c >= '0' && c <= '9') ? (c - '0') : 0;
    }

    /** yyyyMMdd（东八区）。 */
    static String dateString(long nowMs) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
        f.setTimeZone(DATE_TZ);
        return f.format(new Date(nowMs));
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

    /**
     * 给签名后的地址补 {@code &sv=10004&ct=android}（android 端标识）。
     *
     * <p>**不是可选装饰**：2026-12-04 实测，缺这两个参数时 CDN 对 m3u8 一律回空体
     * （curl 看不出状态码差异，ExoPlayer 侧表现为 2004/无内容）—— 所有咪咕频道都取不到流。
     * 它们同时决定上游返回的 {@code RateLevel} 档位，所以不要"清理"成多余查询参数。
     */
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
