package com.jerocine.player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 直播频道列表的两种视图（纯逻辑，无 Android 依赖，JVM 可测）。
 *
 * <p>2026-12-04 用户拍板：浮层不再按分组显示，频道列**直接显示全部频道**；分组列删除，
 * 「最近观看」只去掉 UI（记录逻辑仍保留在 {@link com.jerocine.player.data.LiveFavourites}）。
 * 于是这里只剩两个纯函数：
 * <ul>
 *   <li>{@link #allIndexes} —— 常态视图（0..n-1，源内顺序）；</li>
 *   <li>{@link #favouriteIndexes} —— 长按 MENU 的「只看收藏」视图。</li>
 * </ul>
 *
 * <p>为什么返回「源内下标」而不是频道对象：切台/收藏/记忆一律以源内原始下标为准，
 * 视图只决定**顺序与子集**，映射关系由本类给出，调用方不再自己算。
 *
 * <p>取消分组投影后，频道列的「显示下标 == 源内下标」不再成立（收藏视图是子集），
 * 所以点行时仍必须经下标映射 —— 用返回值 {@code get(displayPos)} 取源内下标。
 */
public final class LiveGrouping {

    private LiveGrouping() {}

    /** 常态视图：全部频道，保持源内顺序。 */
    public static List<Integer> allIndexes(int channelCount) {
        List<Integer> out = new ArrayList<>();
        if (channelCount <= 0) return out;
        for (int i = 0; i < channelCount; i++) out.add(i);
        return out;
    }

    /**
     * 「只看收藏」视图：只保留已收藏的频道，按**源内顺序**（不是收藏时间顺序）。
     *
     * <p>越界下标直接丢弃（源换过之后旧行号可能失效，宁缺勿错）；
     * 传入乱序集合也输出升序，保证列表稳定。
     */
    public static List<Integer> favouriteIndexes(int channelCount, Set<Integer> collected) {
        List<Integer> out = new ArrayList<>();
        if (channelCount <= 0 || collected == null || collected.isEmpty()) return out;
        Set<Integer> seen = new LinkedHashSet<>();
        for (Integer i : collected) {
            if (i != null && i >= 0 && i < channelCount) seen.add(i);
        }
        out.addAll(seen);
        // 2026-12-05: List#sort 是 API 24+，minSdk 21 上 Android 6 会崩。
        // Collections.sort 是 API 1，比较语义一致。
        Collections.sort(out);
        return out;
    }

    /**
     * 显示下标 → 源内下标（越界返回 -1）。
     *
     * <p>频道列可能是「全部」也可能是「只看收藏」的子集，「第 N 行」不等于「第 N 个频道」。
     * 点击 / 触屏 / 遥控 OK 三条路径都必须经这里换算，否则会播成别的频道
     * （2026-12-04 真机反馈「点收藏里的频道，节目对不上」）。
     */
    public static int sourceIndexOf(List<Integer> visible, int displayPos) {
        if (visible == null || displayPos < 0 || displayPos >= visible.size()) return -1;
        Integer idx = visible.get(displayPos);
        return idx == null ? -1 : idx;
    }
}
