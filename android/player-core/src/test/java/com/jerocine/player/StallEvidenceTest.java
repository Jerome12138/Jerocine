package com.jerocine.player;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 「近期是否卡过」的证据窗口（2026-12-14）。
 *
 * 这条决定「测速探针完成后能不能主动换源」：没卡过就不许动，避免明明流畅也切。
 */
public class StallEvidenceTest {

    @Test
    public void 从未卡过时不放行() {
        assertFalse(StallEvidence.fresh(0L, 1_000_000L));
        assertFalse(StallEvidence.fresh(-1L, 1_000_000L));
    }

    @Test
    public void 窗口内卡过放行() {
        long now = 1_000_000L;
        assertTrue(StallEvidence.fresh(now - 1_000L, now));
        assertTrue(StallEvidence.fresh(now - StallEvidence.WINDOW_MS, now)); // 刚好等于窗口
    }

    @Test
    public void 窗口外卡过不放行() {
        long now = 1_000_000L;
        assertFalse(StallEvidence.fresh(now - StallEvidence.WINDOW_MS - 1L, now));
    }

    @Test
    public void 时钟回拨时不放行() {
        assertFalse("now 早于上次卡顿时刻（时钟异常）时宁可不动",
                StallEvidence.fresh(2_000L, 1_000L));
    }

    @Test
    public void 窗口可指定() {
        assertTrue(StallEvidence.fresh(500L, 1_000L, 1_000L));
        assertFalse(StallEvidence.fresh(500L, 1_000L, 100L));
    }
}