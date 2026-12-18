package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 倍速档位常量测试。
 *
 * 锁两件事：① SPEEDS 与 SPEED_LABELS 一一对应、长度一致；
 * ② 档位含 1.3（与 web 端统一，不再是 1.25）。
 */
public class PlayerDialogHelperSpeedTest {

    @Test
    public void speeds_andLabels_aligned() {
        assertEquals("档位与标签数量必须一致",
                PlayerDialogHelper.SPEEDS.length, PlayerDialogHelper.SPEED_LABELS.length);
    }

    @Test
    public void speeds_contains13() {
        boolean has13 = false;
        for (float s : PlayerDialogHelper.SPEEDS) {
            if (Math.abs(s - 1.3f) < 0.001f) has13 = true;
        }
        assertTrue("倍速档位应包含 1.3（与 web 统一）", has13);
    }

    @Test
    public void labels_matchSpeedFormat() {
        for (int i = 0; i < PlayerDialogHelper.SPEEDS.length; i++) {
            String label = PlayerDialogHelper.SPEED_LABELS[i];
            // 标签应以 × 结尾，且数值部分与 SPEEDS 一致
            assertTrue("标签应以 × 结尾: " + label, label.endsWith("×"));
            String numPart = label.replace("×", "").trim();
            float parsed = Float.parseFloat(numPart);
            assertEquals("标签数值与档位一致: " + label,
                    PlayerDialogHelper.SPEEDS[i], parsed, 0.001f);
        }
    }
}
