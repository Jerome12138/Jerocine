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
        assertEquals(1, DanmuSettingsPresets.fontIndex(1000));
        assertEquals(1, DanmuSettingsPresets.fontIndex(9999)); // 越界 → 标准档
        assertEquals(0, DanmuSettingsPresets.areaIndex(0));
        assertEquals(0, DanmuSettingsPresets.areaIndex(37)); // 越界 → 满屏
        assertEquals(1, DanmuSettingsPresets.speedIndex(1000));
    }

    @Test
    public void labels_matchTableLengths() {
        assertEquals(DanmuSettingsPresets.FONT_MILLI.length, DanmuSettingsPresets.FONT_LABELS.length);
        assertEquals(DanmuSettingsPresets.AREA_BOTTOM_PCT.length, DanmuSettingsPresets.AREA_LABELS.length);
        assertEquals(DanmuSettingsPresets.SPEED_MILLI.length, DanmuSettingsPresets.SPEED_LABELS.length);
        assertTrue(DanmuSettingsPresets.OPACITY.length >= 3);
    }
}
