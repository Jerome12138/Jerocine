package com.jerocine.player;

import static java.util.Arrays.asList;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import org.junit.Test;

/** LiveGrouping 分类归集单测（真实分组 / 收藏过滤 / 最近观看过滤 / 越界丢弃）。 */
public class LiveGroupingTest {

    private static List<String> groups(String... g) {
        return new ArrayList<>(Arrays.asList(g));
    }

    @Test
    public void byGroup_keepsFirstSeenOrder() {
        List<LiveGrouping.Category> cs = LiveGrouping.byGroup(
                groups("央视", "卫视", "央视", "地方"));
        assertEquals(3, cs.size());
        assertEquals("央视", cs.get(0).name);
        assertEquals(asList(0, 2), cs.get(0).channelIndexes);
        assertEquals("卫视", cs.get(1).name);
        assertEquals(asList(1), cs.get(1).channelIndexes);
        assertEquals("地方", cs.get(2).name);
        assertEquals(asList(3), cs.get(2).channelIndexes);
    }

    @Test
    public void byGroup_blankGoesToOthers() {
        List<LiveGrouping.Category> cs = LiveGrouping.byGroup(
                groups("央视", "", "  ", "卫视"));
        assertEquals(3, cs.size());
        assertEquals("央视", cs.get(0).name);
        assertEquals(LiveGrouping.GROUP_OTHERS, cs.get(1).name);
        assertEquals(asList(1, 2), cs.get(1).channelIndexes);
        assertEquals("卫视", cs.get(2).name);
    }

    @Test
    public void byGroup_allBlank_degradesToAllChannels() {
        List<LiveGrouping.Category> cs = LiveGrouping.byGroup(groups("", "", ""));
        assertEquals(1, cs.size());
        assertEquals(LiveGrouping.CATEGORY_ALL, cs.get(0).name);
        assertEquals(asList(0, 1, 2), cs.get(0).channelIndexes);
    }

    @Test
    public void byGroup_emptyInput_returnsEmpty() {
        assertTrue(LiveGrouping.byGroup(null).isEmpty());
        assertTrue(LiveGrouping.byGroup(new ArrayList<>()).isEmpty());
    }

    @Test
    public void build_favouritesFirstThenRecentThenGroups() {
        List<LiveGrouping.Category> cs = LiveGrouping.build(
                4, groups("央视", "央视", "卫视", "卫视"),
                new HashSet<>(Arrays.asList(2, 0)),   // 收藏：乱序，输出应升序
                asList(3, 1));                        // 最近：保持倒序输出
        assertEquals(4, cs.size());
        assertTrue(cs.get(0).favourites);
        assertEquals(asList(0, 2), cs.get(0).channelIndexes);
        assertTrue(cs.get(1).recent);
        assertEquals(asList(3, 1), cs.get(1).channelIndexes);
        assertEquals("央视", cs.get(2).name);
        assertEquals("卫视", cs.get(3).name);
    }

    @Test
    public void build_emptyFavouritesAndRecent_stillPlaceholders() {
        // 2026-12-03：空也要占两位，否则用户以为什么都没做
        List<LiveGrouping.Category> cs = LiveGrouping.build(
                2, groups("央视", "卫视"), new HashSet<Integer>(), new ArrayList<Integer>());
        assertEquals(4, cs.size());
        assertTrue(cs.get(0).favourites);
        assertTrue(cs.get(0).channelIndexes.isEmpty());
        assertTrue(cs.get(1).recent);
        assertTrue(cs.get(1).channelIndexes.isEmpty());
        assertEquals("央视", cs.get(2).name);
        assertEquals("卫视", cs.get(3).name);
    }

    @Test
    public void build_dropsOutOfRangeIndexes() {
        // 源从 5 个频道缩到 3 个：收藏里的 0/4/9 只有 0 有效，最近里的 7 丢弃
        List<LiveGrouping.Category> cs = LiveGrouping.build(
                3, groups("a", "a", "a"),
                new HashSet<>(Arrays.asList(0, 4, 9)),
                asList(7, 2));
        assertEquals(3, cs.size()); // ⭐收藏 + 最近观看 + 分组「a」
        assertEquals(asList(0), cs.get(0).channelIndexes);
        assertEquals(asList(2), cs.get(1).channelIndexes);
    }

    @Test
    public void build_allInvalidFavourites_keepsEmptyPlaceholder() {
        List<LiveGrouping.Category> cs = LiveGrouping.build(
                2, groups("a", "b"), new HashSet<>(Arrays.asList(5, 6)), new ArrayList<Integer>());
        assertEquals(4, cs.size());
        assertTrue(cs.get(0).favourites);
        assertTrue(cs.get(0).channelIndexes.isEmpty());
        assertEquals("a", cs.get(2).name);
    }

    @Test
    public void build_recentDedup() {
        List<LiveGrouping.Category> cs = LiveGrouping.build(
                3, groups("a", "a", "a"), new HashSet<Integer>(), asList(1, 1, 2));
        // [0]=⭐收藏（空占位）, [1]=最近观看
        assertTrue(cs.get(1).recent);
        assertEquals(asList(1, 2), cs.get(1).channelIndexes);
    }
}
