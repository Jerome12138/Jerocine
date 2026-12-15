package com.jerocine.player;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 直播页全屏加载层的显隐闸门（2026-12-15，第二次修）。
 *
 * 这里钉住的是两条真实事故，而不是抽象行为：
 *
 * 1. 「目录解析完就收」→ 拉流期间纯黑屏（本轮第一版，用户实测）；
 * 2. 「只在真正可播时收」→ **播放出错时没人收**，加载层永远盖着屏幕
 *    （本轮第二版，用户实测「一直 loading，然后报错 2000」）。
 *
 * 所以断言的重点是：**目录就绪不许收**、**出错必须收**、收的动作幂等。
 */
public class LiveLoadingGateTest {

    private static final int IDLE = 1;      // Player.STATE_IDLE
    private static final int BUFFERING = 2; // Player.STATE_BUFFERING
    private static final int READY = 3;     // Player.STATE_READY
    private static final int ENDED = 4;     // Player.STATE_ENDED

    @Test
    public void 目录就绪后仍然保持加载层_等待拉流与首帧() {
        LiveLoadingGate gate = new LiveLoadingGate();
        gate.show();
        // 目录解析完成没有任何事件 → 必须还在显示（这就是第一版的 bug）
        assertTrue("目录就绪不该收掉全屏加载", gate.isShowing());
    }

    @Test
    public void 播放器进入缓冲_加载层退场交给bufferSpinner() {
        LiveLoadingGate gate = new LiveLoadingGate();
        gate.show();
        assertTrue(gate.onPlaybackState(BUFFERING));
        assertFalse(gate.isShowing());
    }

    @Test
    public void 首帧可播_加载层退场() {
        LiveLoadingGate gate = new LiveLoadingGate();
        gate.show();
        assertTrue(gate.onPlaybackState(READY));
        assertFalse(gate.isShowing());
    }

    @Test
    public void 播放出错_加载层必须收掉() {
        LiveLoadingGate gate = new LiveLoadingGate();
        gate.show();
        // 关键用例：用户点台后源不可用（Media3 2000 = I/O 未细分），
        // 永远走不到 BUFFERING/READY —— 只有错误事件能把它收掉
        assertTrue(gate.onError());
        assertFalse(gate.isShowing());
    }

    @Test
    public void 空闲或已结束状态不改变加载层() {
        LiveLoadingGate gate = new LiveLoadingGate();
        gate.show();
        assertFalse(gate.onPlaybackState(IDLE));
        assertFalse(gate.onPlaybackState(ENDED));
        assertTrue(gate.isShowing());
    }

    @Test
    public void 收掉的动作幂等_重复调用不报错也不复活() {
        LiveLoadingGate gate = new LiveLoadingGate();
        gate.show();
        assertTrue(gate.hide());
        assertFalse("第二次 hide 不该再报「有变化」", gate.hide());
        assertFalse(gate.onError());
        assertFalse(gate.isShowing());
    }

    @Test
    public void 切台时会重新show_出错后仍能再次收起() {
        LiveLoadingGate gate = new LiveLoadingGate();
        gate.show();
        gate.onError();
        gate.show(); // 切到另一个台
        assertTrue(gate.isShowing());
        assertTrue(gate.onPlaybackState(BUFFERING));
        assertFalse(gate.isShowing());
    }
}