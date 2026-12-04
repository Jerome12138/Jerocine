package com.jerocine.player.data;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 「上次在看直播」续播标记（2026-12-04 用户要求）。
 *
 * <p>语义：上一次播放**是直播且看满 30 分钟**，随后退出应用 —— 下次冷启动直接进直播页
 * 续播（源/频道沿用 {@link LiveLastChannel} 的记忆，不用另一份状态）。
 *
 * <p>为什么单独一个标记而不是「有记忆就续播」：记忆只在进过直播页就写，与时长无关；
 * 而用户要的是「看了好一会儿才算追剧状态」。时长口径就是 {@code LiveFavourites
 * .WATCH_THRESHOLD_MS}（30 分钟，与「最近观看」同一门槛，不另立数字）。
 *
 * <p>谁能清掉它（三处，缺一个都会变成「莫名其妙跳直播」）：
 * <ul>
 *   <li>被消费时（启动即清，只续播一次）；</li>
 *   <li>下一次直播收尾但没看满 30 分钟（覆盖成 false）；</li>
 *   <li>点播播放器启动（上一次播放已经不是直播了）。</li>
 * </ul>
 *
 * <p>过期：{@link #TTL_MS} 内有效。更久以前的直播状态再跳进去，用户已经忘了自己在看什么。
 */
public final class LiveResume {

    /** 与 {@link LiveLastChannel} 共用 prefs 文件：两者描述同一件事（上次直播看到哪）。 */
    private static final String PREFS_NAME = "live_last";
    private static final String K_PENDING = "resume_pending";
    private static final String K_AT = "resume_at";

    /** 标记有效期：24 小时。 */
    public static final long TTL_MS = 24L * 60 * 60 * 1000;

    private LiveResume() {}

    /**
     * 纯判定（可单测）：标记有效 = 置位 且 时间戳落在有效期内。
     *
     * @param atMs 置位时刻（毫秒）；&le;0 视为无效
     * @param nowMs 当前时刻（毫秒）
     */
    public static boolean isValid(boolean pending, long atMs, long nowMs) {
        if (!pending || atMs <= 0L) return false;
        long age = nowMs - atMs;
        // 时钟回拨（age &lt; 0）时按「刚置位」处理：宁可续播一次，也别因为用户调了时间就永久失效
        return age < TTL_MS;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /** 置位/清除。{@code on=false} 时一并清掉时间戳，避免残留旧值。 */
    public static void mark(Context c, boolean on, long nowMs) {
        if (c == null) return;
        SharedPreferences p = prefs(c);
        if (on) {
            p.edit().putBoolean(K_PENDING, true).putLong(K_AT, nowMs).apply();
        } else {
            p.edit().putBoolean(K_PENDING, false).remove(K_AT).apply();
        }
    }

    /** 读标记但不消费（调试/日志用）。 */
    public static boolean peek(Context c, long nowMs) {
        if (c == null) return false;
        SharedPreferences p = prefs(c);
        return isValid(p.getBoolean(K_PENDING, false), p.getLong(K_AT, 0L), nowMs);
    }

    /** 读标记并消费（有效才清除；无效的残留也顺手清掉，避免它以后又被 TTL 之外的路径读到）。 */
    public static boolean consume(Context c, long nowMs) {
        if (c == null) return false;
        SharedPreferences p = prefs(c);
        boolean pending = p.getBoolean(K_PENDING, false);
        long at = p.getLong(K_AT, 0L);
        boolean valid = isValid(pending, at, nowMs);
        if (pending) p.edit().putBoolean(K_PENDING, false).remove(K_AT).apply();
        return valid;
    }
}
