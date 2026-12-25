package com.jerocine.player;

/**
 * 弹幕设置面板的档位表（纯逻辑，2026-12-25）—— 透明度 / 字号 / 显示区域 / 速度。
 *
 * <p>持久化都是 int：透明度存 %、字号/速度存千分位（scale×1000）、显示区域存「占屏高 %」
 * （弹幕图层高度按此裁、顶对齐；**不是** DFM 的 setDanmakuMargin——它其实是行间距，
 * 2026-12-25 真机实测误用为区域后 3/4 屏只剩 4 行且重叠）。
 */
public final class DanmuSettingsPresets {

    private DanmuSettingsPresets() {
    }

    /** 透明度档（%）—— 与 web 插件 opacity 档位对齐。 */
    public static final int[] OPACITY = {25, 40, 55, 70, 85, 100};
    public static final int OPACITY_DEFAULT = 100;
    /** 档位平铺显示标签(与 OPACITY 一一对应, 2026-12-25)。 */
    public static final String[] OPACITY_LABELS = {"25%", "40%", "55%", "70%", "85%", "100%"};

    /** 字号档（缩放系数 ×1000 存取）—— 基准 20dp，五档（2026-12-25 用户口径：0.8~1.2）。 */
    public static final int[] FONT_MILLI = {800, 900, 1000, 1100, 1200};
    public static final String[] FONT_LABELS = {"很小", "小", "标准", "大", "很大"};
    public static final int FONT_MILLI_DEFAULT = 1000;

    /** 显示区域档 ——「占屏高 %」：弹幕图层高度按此裁（顶对齐，弹幕只在上部该区域排布）；默认半屏。 */
    public static final int[] AREA_PCT = {100, 75, 50, 25};
    public static final String[] AREA_LABELS = {"满屏", "3/4 屏", "半屏", "1/4 屏"};
    public static final int AREA_PCT_DEFAULT = 50;

    /** 速度档（DFM scrollSpeedFactor ×1000 存取）—— **系数越大越慢**
     * （DFM: Duration.value = 初始时长 × factor，factor 大 → 时长长 → 慢）。
     * 2026-12-25 用户实测「快的变慢」= 旧表把方向写反了，现改为递减：很慢→很快。
     * 标准 1.1 比 DFM 默认 1.0 稍慢一点（用户口径: 标准是我们定的 → 稍慢）。
     */
    public static final int[] SPEED_MILLI = {1600, 1300, 1100, 900, 700};
    public static final String[] SPEED_LABELS = {"很慢", "慢", "标准", "快", "很快"};
    public static final int SPEED_MILLI_DEFAULT = 1100;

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
        return indexOf(FONT_MILLI, milli, 2);
    }

    public static int areaIndex(int pct) {
        return indexOf(AREA_PCT, pct, 2);
    }

    public static int speedIndex(int milli) {
        return indexOf(SPEED_MILLI, milli, 2);
    }
}
