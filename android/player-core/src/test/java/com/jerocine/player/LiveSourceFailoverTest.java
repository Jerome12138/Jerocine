package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 连续失败自动换源的门槛（2026-12-15 用户要求）。
 *
 * 锁三件事：
 * 1. **终态拒绝 1 次就换**（客户端被拉黑/版权受限，同源再试必然同样失败）；
 * 2. **网络类要连续 3 次**才换（单频道坏不足以否定整个源）；
 * 3. 换源尊重"已判定失败"的源、轮转一圈后返回 null（不会无限跳）。
 */
public class LiveSourceFailoverTest {

    @Test
    public void 终态拒绝一次就判定该源不可用() {
        LiveSourceFailover f = new LiveSourceFailover();
        assertTrue(f.recordFailure(0, true));
        assertTrue(f.isDead(0));
    }

    @Test
    public void 网络失败要连续三次() {
        LiveSourceFailover f = new LiveSourceFailover();
        assertFalse(f.recordFailure(0, false));
        assertFalse(f.recordFailure(0, false));
        assertTrue("第三次才判定", f.recordFailure(0, false));
    }

    @Test
    public void 成功一次即清零并复活() {
        LiveSourceFailover f = new LiveSourceFailover();
        f.recordFailure(0, true);
        assertTrue(f.isDead(0));
        f.recordSuccess(0);
        assertFalse(f.isDead(0));
        assertEquals(0, f.failureCount(0));
    }

    @Test
    public void 换源跳过已失败的源_并轮转() {
        LiveSourceFailover f = new LiveSourceFailover();
        f.recordFailure(0, true);      // 咪咕不可用
        assertEquals("从当前源往下找第一个可用的", Integer.valueOf(2),
                f.nextSourceIndex(1, 3)); // 1 -> 2（跳过 0? 不，1+1=2 先命中）
        assertEquals("绕回开头时跳过 0", Integer.valueOf(1),
                f.nextSourceIndex(2, 3));
        assertNull("只剩自己(已死) → null", f.nextSourceIndex(0, 1));
    }

    @Test
    public void 全部源都失败时返回null且可识别() {
        LiveSourceFailover f = new LiveSourceFailover();
        f.recordFailure(0, true);
        f.recordFailure(1, true);
        assertTrue(f.allDead(2));
        assertNull(f.nextSourceIndex(0, 2));
    }
}
