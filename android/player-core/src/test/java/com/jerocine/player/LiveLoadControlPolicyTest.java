package com.jerocine.player;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** LiveLoadControlPolicy 直播缓冲参数单测（M2 起播门槛下调，其余保持现状）。 */
public class LiveLoadControlPolicyTest {

    @Test
    public void liveDefaults_startupLoweredTo1s() {
        LiveLoadControlPolicy p = LiveLoadControlPolicy.LIVE;
        assertEquals(1_000, p.bufferForPlaybackMs());
    }

    @Test
    public void liveDefaults_rebufferUnchanged() {
        // 重缓冲维持 2.5s：起播可以快，但恢复播放的阈值不能降，否则直播抖动会频繁卡顿。
        assertEquals(2_500, LiveLoadControlPolicy.LIVE.bufferForPlaybackAfterRebufferMs());
    }

    @Test
    public void liveDefaults_bufferWindowUnchanged() {
        // 直播滑窗：稳态 20s / 上限 60s，不盲目放大（内存与滑窗对齐）。
        assertEquals(20_000, LiveLoadControlPolicy.LIVE.minBufferMs());
        assertEquals(60_000, LiveLoadControlPolicy.LIVE.maxBufferMs());
    }

    @Test
    public void liveDefaults_backBufferUnchanged() {
        assertEquals(30_000, LiveLoadControlPolicy.LIVE.backBufferMs());
    }

    @Test
    public void startupNeverAboveRebuffer() {
        // 不变量：起播阈值必须 ≤ 重缓冲阈值，否则起播比恢复还苛刻，逻辑倒挂。
        LiveLoadControlPolicy p = LiveLoadControlPolicy.LIVE;
        assertEquals(true, p.bufferForPlaybackMs() <= p.bufferForPlaybackAfterRebufferMs());
    }
}
