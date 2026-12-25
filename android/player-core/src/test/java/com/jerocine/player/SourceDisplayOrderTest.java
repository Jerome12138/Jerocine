package com.jerocine.player;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

/**
 * 切源弹窗显示排序（2026-12-24）：
 * 测速成功按耗时升序在前 → 未测居中 → 测速失败最后；并列保持源表原序；
 * 显示序→源下标映射用于 checkedIndex / 点击换算（sourceList 本身不重排）。
 */
public class SourceDisplayOrderTest {

    private static SourceSpeedRanker.Result ok(int idx, long ms) {
        return new SourceSpeedRanker.Result(idx, true, ms);
    }

    private static SourceSpeedRanker.Result fail(int idx) {
        return new SourceSpeedRanker.Result(idx, false, 5000);
    }

    @Test
    public void okAsc_thenUnknown_thenFailed_stableTies() {
        String[] ids = {"a", "b", "c", "d", "e", "f"};
        Map<String, SourceSpeedRanker.Result> byId = new HashMap<>();
        byId.put("a", fail(0));          // 失败 → 最后
        byId.put("b", ok(1, 500));       // 成功
        byId.put("c", ok(2, 300));       // 成功（最快）
        byId.put("d", ok(3, 500));       // 成功（与 b 并列，原序 b 在 d 前）
        // e 未测 → 居中
        byId.put("f", fail(5));          // 失败（与 a 并列，原序 a 在 f 前）

        int[] order = SourceDisplayOrder.order(ids, byId);

        // 期待显示序：c(300) → b(500) → d(500) → e(未测) → a(失败) → f(失败)
        assertArrayEquals(new int[]{2, 1, 3, 4, 0, 5}, order);
    }

    @Test
    public void missingMapOrAllUnknown_keepsOriginalOrder() {
        String[] ids = {"s0", "s1", "s2"};
        assertArrayEquals(new int[]{0, 1, 2}, SourceDisplayOrder.order(ids, null));
        assertArrayEquals(new int[]{0, 1, 2}, SourceDisplayOrder.order(ids, new HashMap<>()));
    }

    @Test
    public void displayIndexOf_mapsBackToSourceIndex() {
        int[] order = {2, 1, 3, 4, 0, 5};
        assertEquals(4, SourceDisplayOrder.displayIndexOf(order, 0));
        assertEquals(1, SourceDisplayOrder.displayIndexOf(order, 1));
        assertEquals(0, SourceDisplayOrder.displayIndexOf(order, 2));
        assertEquals(5, SourceDisplayOrder.displayIndexOf(order, 5));
    }

    @Test
    public void displayIndexOf_notFound_fallsBackToZero() {
        assertEquals(0, SourceDisplayOrder.displayIndexOf(new int[]{1, 2}, 9));
        assertEquals(0, SourceDisplayOrder.displayIndexOf(null, 0));
    }

    // ---- 优选源永远显示在前面（2026-12-25）----

    @Test
    public void preferredSourcesAlwaysFirst_evenIfSlowerOrFailed() {
        String[] ids = {"a", "b", "c", "d"};
        Map<String, SourceSpeedRanker.Result> byId = new HashMap<>();
        byId.put("a", ok(0, 100));      // 最快但非优选
        byId.put("b", ok(1, 900));      // 优选（较慢）
        byId.put("c", fail(2));         // 优选（测速失败）—— 仍排在非优选前
        byId.put("d", ok(3, 200));      // 非优选
        java.util.Set<String> preferred = new java.util.HashSet<>(java.util.Arrays.asList("b", "c"));
        int[] order = SourceDisplayOrder.order(ids, byId, preferred);
        // 优选组（c 失败在 b 后? 组内仍按测速规则: 成功 b(900) → 失败 c）→ 非优选组: a(100) → d(200)
        assertArrayEquals(new int[]{1, 2, 0, 3}, order);
    }

    @Test
    public void preferredSources_withoutSpeedData_stillFirst() {
        String[] ids = {"s0", "s1", "s2"};
        int[] order = SourceDisplayOrder.order(ids, null,
                new java.util.HashSet<>(java.util.Arrays.asList("s2")));
        assertArrayEquals(new int[]{2, 0, 1}, order);
    }

    @Test
    public void nullPreferred_keepsLegacyOrdering() {
        String[] ids = {"a", "b"};
        Map<String, SourceSpeedRanker.Result> byId = new HashMap<>();
        byId.put("a", ok(0, 900));
        byId.put("b", ok(1, 100));
        // 无优选信息 → 旧规则（快者在前）
        assertArrayEquals(new int[]{1, 0}, SourceDisplayOrder.order(ids, byId, null));
    }
}
