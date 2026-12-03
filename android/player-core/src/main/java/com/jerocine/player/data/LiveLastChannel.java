package com.jerocine.player.data;

import android.content.SharedPreferences;

/**
 * 直播「上次观看」记忆（本地 SharedPreferences，直播专用）。
 *
 * <p>持久化：上次源 ID + 上次频道下标 + 浮层焦点列/行。切源/切频道/切分组/切焦点时即时落盘；
 * 进入直播页按记忆恢复（直接跳到上次位置，无记忆落第一个源第一频道）。
 *
 * <p>纯工具类，clampChannel 为纯函数可单测。
 */
public final class LiveLastChannel {

    private static final String PREFS_NAME = "live_last";
    private static final String K_SRC = "src";
    private static final String K_CH = "ch";
    private static final String K_COL = "col";
    private static final String K_ROW = "row";

    private LiveLastChannel() {}

    public static String prefsName() { return PREFS_NAME; }

    /** 频道下标钳制：越界/空表回最近有效位置。 */
    public static int clampChannel(int idx, int size) {
        if (size <= 0) return 0;
        if (idx < 0) return 0;
        if (idx > size - 1) return size - 1;
        return idx;
    }

    public static void save(SharedPreferences p, String sourceId, int channelIndex,
                            int focusColumn, int focusRow) {
        p.edit()
                .putString(K_SRC, sourceId)
                .putInt(K_CH, channelIndex)
                .putInt(K_COL, focusColumn)
                .putInt(K_ROW, focusRow)
                .apply();
    }

    public static String sourceId(SharedPreferences p) { return p.getString(K_SRC, ""); }

    /** 频道下标；-1 = 未设置。 */
    public static int channelIndex(SharedPreferences p) { return p.getInt(K_CH, -1); }

    /** 浮层焦点列（0=源/1=分组/2=频道/3=指南）；-1 = 未设置。 */
    public static int focusColumn(SharedPreferences p) { return p.getInt(K_COL, -1); }

    /** 浮层焦点行；-1 = 未设置。 */
    public static int focusRow(SharedPreferences p) { return p.getInt(K_ROW, -1); }

    public static void clear(SharedPreferences p) { p.edit().clear().apply(); }
}
