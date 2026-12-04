package com.jerocine.player.data;

import android.content.SharedPreferences;

/**
 * 直播「上次观看」记忆（本地 SharedPreferences，直播专用）。
 *
 * <p>持久化：上次源 ID + 上次频道下标。切源/切频道时即时落盘；进入直播页按记忆恢复
 * （直接跳到上次位置，无记忆落第一个源第一频道）。
 *
 * <p>2026-12-04：**不再记忆浮层焦点列**——用户要求每次打开浮层都落在频道列，
 * 于是 focusColumn/focusRow 两个字段一并删除（此前只写不读，是死字段）。
 *
 * <p>纯工具类，clampChannel 为纯函数可单测。
 */
public final class LiveLastChannel {

    private static final String PREFS_NAME = "live_last";
    private static final String K_SRC = "src";
    private static final String K_CH = "ch";

    private LiveLastChannel() {}

    public static String prefsName() { return PREFS_NAME; }

    /** 频道下标钳制：越界/空表回最近有效位置。 */
    public static int clampChannel(int idx, int size) {
        if (size <= 0) return 0;
        if (idx < 0) return 0;
        if (idx > size - 1) return size - 1;
        return idx;
    }

    public static void save(SharedPreferences p, String sourceId, int channelIndex) {
        p.edit()
                .putString(K_SRC, sourceId)
                .putInt(K_CH, channelIndex)
                .apply();
    }

    public static String sourceId(SharedPreferences p) { return p.getString(K_SRC, ""); }

    /** 频道下标；-1 = 未设置。 */
    public static int channelIndex(SharedPreferences p) { return p.getInt(K_CH, -1); }

    public static void clear(SharedPreferences p) { p.edit().clear().apply(); }
}
