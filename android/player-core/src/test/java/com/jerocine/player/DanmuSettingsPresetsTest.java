package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 弹幕设置档位表单测（2026-12-25 M3）—— 循环步进 / 按值定位 / 档位表长度一致。 */
public class DanmuSettingsPresetsTest {

    @Test
    public void step_wrapsBothDirections() {
        int n = DanmuSettingsPresets.FONT_MILLI.length;
        assertEquals(1, DanmuSettingsPresets.step(0, 1, n));
        assertEquals(0, DanmuSettingsPresets.step(n - 1, 1, n)); // 到尾回绕到头
        assertEquals(n - 1, DanmuSettingsPresets.step(0, -1, n)); // 到头回绕到尾
        assertEquals(0, DanmuSettingsPresets.step(0, 0, n));
    }

    @Test
    public void indexOf_fallsBackToDefault() {
        assertEquals(4, DanmuSettingsPresets.opacityIndex(85));
        assertEquals(DanmuSettingsPresets.OPACITY.length - 1, DanmuSettingsPresets.opacityIndex(100));
        // 旧值/越界 → 默认档（透明度=100% 最后一档）
        assertEquals(DanmuSettingsPresets.OPACITY.length - 1, DanmuSettingsPresets.opacityIndex(63));
        assertEquals(2, DanmuSettingsPresets.fontIndex(1000));
        assertEquals(2, DanmuSettingsPresets.fontIndex(9999)); // 越界 → 默认（标准）
        assertEquals(2, DanmuSettingsPresets.areaIndex(50));   // 默认 = 半屏
        assertEquals(2, DanmuSettingsPresets.areaIndex(37));   // 越界 → 默认（半屏）
        assertEquals(2, DanmuSettingsPresets.speedIndex(1100));
    }

    @Test
    public void fontAndSpeed_areFiveGrades() {
        // 2026-12-25 用户口径: 字号 / 速度 分 5 档；字号默认标准档，区域默认半屏
        assertEquals(5, DanmuSettingsPresets.FONT_MILLI.length);
        assertEquals(5, DanmuSettingsPresets.SPEED_MILLI.length);
        assertEquals(5, DanmuSettingsPresets.FONT_LABELS.length);
        assertEquals(5, DanmuSettingsPresets.SPEED_LABELS.length);
        assertEquals(1000, DanmuSettingsPresets.FONT_MILLI_DEFAULT);
        assertEquals(1100, DanmuSettingsPresets.SPEED_MILLI_DEFAULT);
        assertEquals(50, DanmuSettingsPresets.AREA_PCT_DEFAULT);
        // 字号升序（值越大字号越大）；速度**递减**（DFM scrollSpeedFactor 越大越慢 → 很慢→很快 从大到小）
        assertIncr(DanmuSettingsPresets.FONT_MILLI);
        assertDecr(DanmuSettingsPresets.SPEED_MILLI);
    }

    private static void assertIncr(int[] a) {
        for (int i = 1; i < a.length; i++) assertTrue(a[i] > a[i - 1]);
    }

    private static void assertDecr(int[] a) {
        for (int i = 1; i < a.length; i++) assertTrue(a[i] < a[i - 1]);
    }

    @Test
    public void labels_matchTableLengths() {
        assertEquals(DanmuSettingsPresets.FONT_MILLI.length, DanmuSettingsPresets.FONT_LABELS.length);
        assertEquals(DanmuSettingsPresets.AREA_PCT.length, DanmuSettingsPresets.AREA_LABELS.length);
        assertEquals(DanmuSettingsPresets.SPEED_MILLI.length, DanmuSettingsPresets.SPEED_LABELS.length);
        assertTrue(DanmuSettingsPresets.OPACITY.length >= 3);
    }
}
