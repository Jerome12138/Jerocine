package com.jerocine.player;

import static java.util.Arrays.asList;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.Test;

/**
 * 频道列两种视图的单测（2026-12-04 三列定稿）。
 *
 * <p>分组列删除、频道列直接显示全部频道，所以这里只测两个纯函数：
 * 全部视图 / 只看收藏视图，以及显示下标到源内下标的换算。
 */
public class LiveGroupingTest {

    // ============================ allIndexes ============================

    @Test
    public void allIndexes_returnsEveryIndexInOrder() {
        assertEquals(asList(0, 1, 2, 3), LiveGrouping.allIndexes(4));
    }

    @Test
    public void allIndexes_emptyOrNegative_returnsEmpty() {
        assertTrue(LiveGrouping.allIndexes(0).isEmpty());
        assertTrue(LiveGrouping.allIndexes(-1).isEmpty());
    }

    // ============================ favouriteIndexes ============================

    @Test
    public void favouriteIndexes_sortsAndDedupes() {
        // 收藏集合是乱序 Set，输出必须按源内顺序、且不重复
        Set<Integer> favs = new HashSet<>(Arrays.asList(3, 1, 1));
        assertEquals(asList(1, 3), LiveGrouping.favouriteIndexes(5, favs));
    }

    @Test
    public void favouriteIndexes_dropsOutOfRange() {
        // 源换过之后旧行号可能失效：越界下标必须丢弃（宁缺勿错）
        Set<Integer> favs = new HashSet<>(Arrays.asList(-1, 0, 9));
        assertEquals(asList(0), LiveGrouping.favouriteIndexes(3, favs));
    }

    @Test
    public void favouriteIndexes_emptyInputs_returnEmpty() {
        assertTrue(LiveGrouping.favouriteIndexes(0, new HashSet<Integer>()).isEmpty());
        assertTrue(LiveGrouping.favouriteIndexes(5, null).isEmpty());
        assertTrue(LiveGrouping.favouriteIndexes(5, new HashSet<Integer>()).isEmpty());
    }

    // ============================ sourceIndexOf ============================

    @Test
    public void sourceIndexOf_mapsSubsetToSourceIndex() {
        // 「只看收藏」里第 0 行可能是源内第 7 个频道 —— 点它必须播第 7 个
        List<Integer> view = asList(7, 2, 9);
        assertEquals(7, LiveGrouping.sourceIndexOf(view, 0));
        assertEquals(2, LiveGrouping.sourceIndexOf(view, 1));
        assertEquals(9, LiveGrouping.sourceIndexOf(view, 2));
    }

    @Test
    public void sourceIndexOf_outOfRange_returnsMinusOne() {
        List<Integer> view = asList(7, 2);
        assertEquals(-1, LiveGrouping.sourceIndexOf(view, -1));
        assertEquals(-1, LiveGrouping.sourceIndexOf(view, 2));
        assertEquals(-1, LiveGrouping.sourceIndexOf(new ArrayList<Integer>(), 0));
        assertEquals(-1, LiveGrouping.sourceIndexOf(null, 0));
    }
}
