package com.jerocine.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** {@link DanmuClock} 纯逻辑单测 — 弹幕时钟锚点与 seek 校准判定（2026-12-25 M1）。 */
public class DanmuClockTest {

    private static final long T0 = 100_000L;

    @Test
    public void paused_alwaysFalse_andResetsAnchor() {
        DanmuClock c = new DanmuClock();
        c.reset(0, T0);
        // 暂停期间位置不变: 恒 false 且重锚到当前位置
        assertFalse(c.needsSeek(5000, false, T0 + 60_000));
        // 重锚后恢复播放: 从新锚点外推, 位置一致则 false
        assertFalse(c.needsSeek(5000 + 1000, true, T0 + 61_000));
    }

    @Test
    public void playing_withinThreshold_noSeek() {
        DanmuClock c = new DanmuClock();
        c.reset(0, T0);
        // DFM 内部时钟 = 真实时间外推: 1000ms 真实流逝 → 估 1000, 播放器 1000 → 偏差 0
        assertFalse(c.needsSeek(1000, true, T0 + 1000));
        assertFalse(c.needsSeek(1150, true, T0 + 1000)); // 阈值内(1.2s)不校准
    }

    @Test
    public void playing_beyondThreshold_seeksAndReanchors() {
        DanmuClock c = new DanmuClock();
        c.reset(0, T0);
        // 1.3x 倍速: 4s 真实流逝 → 播放器 5200, DFM 估 4000 → 偏差 1200 未超 → 不校准
        assertFalse(c.needsSeek(5200, true, T0 + 4000));
        // 6s 真实流逝 → 播放器 7800, DFM 估 6000 → 偏差 1800 超阈 → 校准
        assertTrue(c.needsSeek(7800, true, T0 + 6000));
        // 校准内部已重锚(7800, T0+6000): 紧接着同帧再判 → 不再 seek
        assertFalse(c.needsSeek(7800, true, T0 + 6000));
    }

    @Test
    public void seekBackward_triggersCalibration() {
        DanmuClock c = new DanmuClock();
        c.reset(0, T0);
        // 播放器向后 seek: DFM 估 5000, 播放器 0 → 偏差超阈 → 校准
        assertTrue(c.needsSeek(0, true, T0 + 5000));
        assertFalse(c.needsSeek(200, true, T0 + 5300)); // 重锚后恢复线性
    }
}
