package com.jerocine.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 「加载中」必有终点（2026-12-15）。
 *
 * 锁三件事：
 * 1. 没到点不报、到点且仍在加载 → 报一次；
 * 2. **同一个 window 只报一次**（否则用户会被超时提示刷屏）；
 * 3. 加载 UI 已被别的路径收掉时**不算超时**（否则会给出误导性的"超时"提示）。
 */
public class LoadDeadlineTest {

    @Test
    public void 未到点不报() {
        LoadDeadline d = new LoadDeadline(15_000L);
        d.start(1_000L);
        assertFalse(d.expired(2_000L, true));
        assertFalse(d.expired(15_999L, true));
    }

    @Test
    public void 到点且仍在加载则报一次() {
        LoadDeadline d = new LoadDeadline(15_000L);
        d.start(1_000L);
        assertTrue(d.expired(16_000L, true));
        assertFalse("同一 window 只报一次", d.expired(30_000L, true));
    }

    @Test
    public void 加载已被收掉时不算超时() {
        LoadDeadline d = new LoadDeadline(1_000L);
        d.start(0L);
        assertFalse("UI 已收 → 不是超时", d.expired(5_000L, false));
        assertFalse("并且计时结束", d.isRunning());
    }

    @Test
    public void 取消后不再计时() {
        LoadDeadline d = new LoadDeadline(1_000L);
        d.start(0L);
        d.cancel();
        assertFalse(d.expired(9_999L, true));
        assertFalse(d.isRunning());
    }

    @Test
    public void 重新开始会重置并允许再报一次() {
        LoadDeadline d = new LoadDeadline(1_000L);
        d.start(0L);
        assertTrue(d.expired(2_000L, true));
        d.start(10_000L); // 切台重新加载
        assertFalse(d.expired(10_500L, true));
        assertTrue(d.expired(12_000L, true));
    }
}
