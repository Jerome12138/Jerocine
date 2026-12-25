package com.jerocine.player;

/**
 * 弹幕设置面板的档位表（纯逻辑，2026-12-25）—— 透明度 / 字号 / 显示区域 / 速度。
 *
 * <p>持久化都是 int：透明度存 %、字号/速度存千分位（scale×1000）、显示区域存「底部预留 %」
 * （DFM 的 {@code setDanmakuMargin(px)} 只支持底部预留，与 web 插件 margin 语义一致）。
 * 左右键循环切换（到头回绕）。
 */
public final class DanmuSettingsPresets {

    private DanmuSettingsPresets() {
    }

    /** 透明度档（%）—— 与 web 插件 opacity 档位对齐。 */
    public static final int[] OPACITY = {25, 40, 55, 70, 85, 100};
    public static final int OPACITY_DEFAULT = 100;
    /** 档位平铺显示标签(与 OPACITY 一一对应, 2026-12-25)。 */
    public static final String[] OPACITY_LABELS = {"25%", "40%", "55%", "70%", "85%", "100%"};

    /** 字号档（缩放系数 ×1000 存取）—— 基准 28dp。 */
    public static final int[] FONT_MILLI = {800, 1000, 1250};
    public static final String[] FONT_LABELS = {"小", "标准", "大"};
    public static final int FONT_MILLI_DEFAULT = 1000;

    /** 显示区域档 ——「底部预留 %」：满屏 0 / 3-4 屏 25 / 半屏 50 / 1-4 屏 75（DFM 只支持底部预留）。 */
    public static final int[] AREA_BOTTOM_PCT = {0, 25, 50, 75};
    public static final String[] AREA_LABELS = {"满屏", "3/4 屏", "半屏", "1/4 屏"};
    public static final int AREA_BOTTOM_PCT_DEFAULT = 0;

    /** 速度档（滚动系数 ×1000 存取）：&lt;1 更慢、&gt;1 更快。 */
    public static final int[] SPEED_MILLI = {700, 1000, 1500};
    public static final String[] SPEED_LABELS = {"慢", "标准", "快"};
    public static final int SPEED_MILLI_DEFAULT = 1000;

    /** 循环步进：到头回绕（dir=±1）。 */
    public static int step(int cur, int dir, int len) {
        if (len <= 0) return 0;
        int n = cur + dir;
        if (n < 0) return len - 1;
        if (n >= len) return 0;
        return n;
    }

    /** 找当前值所在档；对不上（旧值/越界）落到默认档。 */
    public static int indexOf(int[] table, int value, int defaultIdx) {
        for (int i = 0; i < table.length; i++) {
            if (table[i] == value) return i;
        }
        return defaultIdx;
    }

    public static int opacityIndex(int pct) {
        return indexOf(OPACITY, pct, OPACITY.length - 1);
    }

    public static int fontIndex(int milli) {
        return indexOf(FONT_MILLI, milli, 1);
    }

    public static int areaIndex(int pct) {
        return indexOf(AREA_BOTTOM_PCT, pct, 0);
    }

    public static int speedIndex(int milli) {
        return indexOf(SPEED_MILLI, milli, 1);
    }
}
