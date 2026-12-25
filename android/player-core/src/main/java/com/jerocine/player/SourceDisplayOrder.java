package com.jerocine.player;

import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;

/**
 * 切源弹窗列表的显示排序（纯逻辑，JVM 可测；2026-12-24）。
 *
 * <p>规则（2026-12-25 起）：**优选源永远排在最前**（服务端 tier == preferred，见 {@link SourceTier}）；
 * 同组内：测速成功按 {@code elapsedMs} 升序在前 → 未测居中 → 测速失败最后；
 * 同一档并列（同耗时 / 都未测 / 都失败）保持源表原序（稳定，确定性）。
 * {@code sourceList} 本身**不重排** —— {@code currentSourceIndex} 等依赖原序，
 * 弹窗用「显示序 → 源下标」映射数组换算点击/选中。
 */
public final class SourceDisplayOrder {

    private SourceDisplayOrder() {
    }

    /**
     * @param sourceIds 源 id 数组（源表原序，长度 = 源数）
     * @param speedById 源 id → 测速结果（null / 缺键 = 未测）
     * @return 显示序数组：{@code order[显示位置] = 源下标}
     */
    public static int[] order(String[] sourceIds,
                              Map<String, SourceSpeedRanker.Result> speedById) {
        return order(sourceIds, speedById, null);
    }

    /**
     * @param preferredIds 优选源 id 集合（服务端 tier == preferred）；null/空 = 无优选数据（不前置）
     * @return 显示序数组：{@code order[显示位置] = 源下标}（优选永远在最前，组内再按测速规则）
     */
    public static int[] order(String[] sourceIds,
                              Map<String, SourceSpeedRanker.Result> speedById,
                              java.util.Set<String> preferredIds) {
        int n = sourceIds == null ? 0 : sourceIds.length;
        Integer[] idx = new Integer[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        Comparator<Integer> cmp = (a, b) -> {
            // 优选源永远显示在前面（2026-12-25 用户口径）—— 先比档位再比测速
            boolean pa = preferredIds != null && sourceIds[a] != null && preferredIds.contains(sourceIds[a]);
            boolean pb = preferredIds != null && sourceIds[b] != null && preferredIds.contains(sourceIds[b]);
            if (pa != pb) return pa ? -1 : 1;
            SourceSpeedRanker.Result ra = resultOf(sourceIds[a], speedById);
            SourceSpeedRanker.Result rb = resultOf(sourceIds[b], speedById);
            int ka = rank(ra);
            int kb = rank(rb);
            if (ka != kb) return Integer.compare(ka, kb);
            if (ka == 0) {
                int c = Long.compare(ra.elapsedMs, rb.elapsedMs);
                if (c != 0) return c;
            }
            return Integer.compare(a, b); // 并列保持原序
        };
        Arrays.sort(idx, cmp);
        int[] out = new int[n];
        for (int i = 0; i < n; i++) out[i] = idx[i];
        return out;
    }

    /** 源下标 → 显示位置（checkedIndex 用）；找不到（不应发生）回退 0 保下标合法。 */
    public static int displayIndexOf(int[] order, int sourceIndex) {
        if (order == null) return 0;
        for (int i = 0; i < order.length; i++) {
            if (order[i] == sourceIndex) return i;
        }
        return 0;
    }

    private static SourceSpeedRanker.Result resultOf(
            String id, Map<String, SourceSpeedRanker.Result> speedById) {
        if (id == null || id.isEmpty() || speedById == null) return null;
        return speedById.get(id);
    }

    /** 0 = 测速成功；1 = 未测；2 = 测速失败。 */
    private static int rank(SourceSpeedRanker.Result r) {
        if (r == null) return 1;
        return r.ok ? 0 : 2;
    }
}