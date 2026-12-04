package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 直播落点决策（切台步进 / 换源保序号）—— 纯逻辑 JVM 单测。
 *
 * <p>历史：2026-11-07 的「←→ 双击换源」判定已随 2026-12-03 定稿删除（←→ 改为切台，
 * 换源只在浮层源列按 OK），对应用例一并移除。
 */
public class LiveKeyPolicyTest {

    // ============================ stepChannel(切台步进) ============================

    @Test
    public void stepChannel_clampsAtBothEnds() {
        // 到头停住不回绕: 首台再 ← 停在 0, 末台再 → 停在 size-1
        assertEquals(0, LiveKeyPolicy.stepChannel(0, -1, 5));
        assertEquals(4, LiveKeyPolicy.stepChannel(4, 1, 5));
        // 大步幅同样钳到端点
        assertEquals(0, LiveKeyPolicy.stepChannel(1, -3, 5));
        assertEquals(4, LiveKeyPolicy.stepChannel(2, 5, 5));
        // 窗口内正常步进
        assertEquals(3, LiveKeyPolicy.stepChannel(2, 1, 5));
        assertEquals(1, LiveKeyPolicy.stepChannel(2, -1, 5));
    }

    @Test
    public void stepChannel_nonPositiveSize_returnsZero() {
        assertEquals(0, LiveKeyPolicy.stepChannel(0, 1, 0));
        assertEquals(0, LiveKeyPolicy.stepChannel(3, -1, -2));
    }

    // ============================ channelIndexForNewSource(换源保序号) ============================

    @Test
    public void channelIndexForNewSource_clamps() {
        assertEquals(2, LiveKeyPolicy.channelIndexForNewSource(2, 5));   // 范围内原样保留
        assertEquals(4, LiveKeyPolicy.channelIndexForNewSource(7, 5));   // 越末钳到 newSize-1
        assertEquals(0, LiveKeyPolicy.channelIndexForNewSource(-1, 5));  // 负值钳到 0
    }

    @Test
    public void channelIndexForNewSource_nonPositiveSize_returnsZero() {
        assertEquals(0, LiveKeyPolicy.channelIndexForNewSource(3, 0));
        assertEquals(0, LiveKeyPolicy.channelIndexForNewSource(3, -1));
    }

    // ============================ BoundaryWrap（到头/到尾成环） ============================

    @Test
    public void boundaryWrap_firstPressOnlyHints() {
        LiveKeyPolicy.BoundaryWrap w = new LiveKeyPolicy.BoundaryWrap();
        // 撞边界的第一下不环回去，只作为提示（长按一路滑到底不该立刻跳回开头）
        assertFalse(w.wrapOnSecondPress(+1, 1_000L));
    }

    @Test
    public void boundaryWrap_secondPressWithinWindowWraps() {
        LiveKeyPolicy.BoundaryWrap w = new LiveKeyPolicy.BoundaryWrap();
        assertFalse(w.wrapOnSecondPress(+1, 1_000L));
        assertTrue(w.wrapOnSecondPress(+1, 1_000L + 800L));
    }

    @Test
    public void boundaryWrap_windowBoundaryStillWraps() {
        LiveKeyPolicy.BoundaryWrap w = new LiveKeyPolicy.BoundaryWrap();
        assertFalse(w.wrapOnSecondPress(+1, 1_000L));
        // 恰好等于窗口长度按「窗口内」算（<=），与类注释一致
        assertTrue(w.wrapOnSecondPress(+1,
                1_000L + LiveKeyPolicy.BoundaryWrap.WINDOW_MS));
    }

    @Test
    public void boundaryWrap_oppositeDirectionRestarts() {
        LiveKeyPolicy.BoundaryWrap w = new LiveKeyPolicy.BoundaryWrap();
        assertFalse(w.wrapOnSecondPress(+1, 1_000L));
        // 换方向：上一次是「到尾」，这次是「到头」，不该被当成第二下
        assertFalse(w.wrapOnSecondPress(-1, 1_100L));
        assertTrue(w.wrapOnSecondPress(-1, 1_200L));
    }

    @Test
    public void boundaryWrap_tooLateRestarts() {
        LiveKeyPolicy.BoundaryWrap w = new LiveKeyPolicy.BoundaryWrap();
        assertFalse(w.wrapOnSecondPress(+1, 1_000L));
        assertFalse(w.wrapOnSecondPress(+1,
                1_000L + LiveKeyPolicy.BoundaryWrap.WINDOW_MS + 1));
    }

    @Test
    public void boundaryWrap_clearResets() {
        LiveKeyPolicy.BoundaryWrap w = new LiveKeyPolicy.BoundaryWrap();
        assertFalse(w.wrapOnSecondPress(+1, 1_000L));
        w.clear(); // 正常切台成功
        assertFalse(w.wrapOnSecondPress(+1, 1_100L)); // 不该被上轮残留算成第二下
    }

    @Test
    public void boundaryWrap_afterWrapNeedsTwoPressesAgain() {
        LiveKeyPolicy.BoundaryWrap w = new LiveKeyPolicy.BoundaryWrap();
        assertFalse(w.wrapOnSecondPress(+1, 1_000L));
        assertTrue(w.wrapOnSecondPress(+1, 1_100L));
        // 环回去之后再撞边界，仍要重新数两下（否则会变成一路狂跳）
        assertFalse(w.wrapOnSecondPress(+1, 1_200L));
        assertTrue(w.wrapOnSecondPress(+1, 1_300L));
    }
}
