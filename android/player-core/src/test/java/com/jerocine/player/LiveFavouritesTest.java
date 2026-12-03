package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.jerocine.player.data.LiveFavourites;

import org.junit.Test;

/** LiveFavourites 收藏/最近观看纯逻辑单测。 */
public class LiveFavouritesTest {

    @Test public void toggleCollect() {
        LiveFavourites f = new LiveFavourites();
        assertFalse(f.isCollected("src1", 3));
        f.toggleCollect("src1", 3);
        assertTrue(f.isCollected("src1", 3));
        f.toggleCollect("src1", 3);
        assertFalse(f.isCollected("src1", 3));
    }

    @Test public void recent_onlyAfterThreshold() {
        LiveFavourites f = new LiveFavourites();
        f.recordWatch("src1", 5, 10 * 60 * 1000L);       // 10 分钟，不足
        assertFalse(f.recentContains("src1", 5));
        f.recordWatch("src1", 5, LiveFavourites.WATCH_THRESHOLD_MS); // 恰好 30 分钟
        assertTrue(f.recentContains("src1", 5));
    }

    @Test public void recent_cap10() {
        LiveFavourites f = new LiveFavourites();
        for (int i = 0; i < 15; i++) f.recordWatch("s", i, 40 * 60 * 1000L);
        assertEquals(10, f.recentSize());
    }

    @Test public void recent_dedupAndOrder() {
        LiveFavourites f = new LiveFavourites();
        f.recordWatch("s", 1, 40 * 60 * 1000L);
        f.recordWatch("s", 2, 40 * 60 * 1000L);
        f.recordWatch("s", 1, 40 * 60 * 1000L); // 重复，更新到最前
        assertEquals(2, f.recentSize());
        assertEquals("s", f.recentAt(0).sourceId);
        assertEquals(1, f.recentAt(0).channelIndex);
        assertEquals("s", f.recentAt(1).sourceId);
        assertEquals(2, f.recentAt(1).channelIndex);
    }

    @Test public void recent_oldestDroppedWhenOverCap() {
        LiveFavourites f = new LiveFavourites();
        for (int i = 0; i < 10; i++) f.recordWatch("s", i, 40 * 60 * 1000L);
        f.recordWatch("s", 99, 40 * 60 * 1000L); // 第 11 个，挤掉最早的 i=0
        assertEquals(10, f.recentSize());
        assertFalse(f.recentContains("s", 0));
        assertTrue(f.recentContains("s", 99));
    }

    @Test public void collectAndRecentIndependent() {
        LiveFavourites f = new LiveFavourites();
        f.toggleCollect("s", 1);
        f.recordWatch("s", 2, 40 * 60 * 1000L);
        assertTrue(f.isCollected("s", 1));
        assertFalse(f.isCollected("s", 2));
        assertTrue(f.recentContains("s", 2));
        assertFalse(f.recentContains("s", 1));
    }

    @Test public void restoreRecent_skipsThresholdButKeepsOrder() {
        LiveFavourites f = new LiveFavourites();
        f.restoreRecent("s", 5, 1000L);
        f.restoreRecent("s", 6, 3000L);
        f.restoreRecent("s", 7, 2000L);
        // 按 ts 倒序: 6(3000) > 7(2000) > 5(1000)
        assertEquals(3, f.recentSize());
        assertEquals(6, f.recentAt(0).channelIndex);
        assertEquals(7, f.recentAt(1).channelIndex);
        assertEquals(5, f.recentAt(2).channelIndex);
    }

    @Test public void restoreRecent_dedupeAndCap() {
        LiveFavourites f = new LiveFavourites();
        for (int i = 0; i < 12; i++) f.restoreRecent("s", i, 1000L + i);
        assertEquals(LiveFavourites.RECENT_MAX, f.recentSize());
        // 重复恢复同一键 → 不新增, 置到对应位置
        f.restoreRecent("s", 11, 9999L);
        assertEquals(LiveFavourites.RECENT_MAX, f.recentSize());
        assertEquals(11, f.recentAt(0).channelIndex);
    }
}
