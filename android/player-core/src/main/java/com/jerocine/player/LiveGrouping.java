package com.jerocine.player;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 直播频道分类归集（纯逻辑，无 Android 依赖，JVM 可测）。
 *
 * <p>把「源内频道表 + 各频道分组名 + 收藏/最近观看」归集成分类列要渲染的条目，
 * 并给出每个分类对应的**源内频道下标集合**（频道列按它做投影显示）。
 *
 * <p>分类顺序固定：⭐ 我的收藏 → 最近观看 → 真实分组（按首次出现顺序，去重）。
 * 真实分组为空时退化为单个「全部频道」，避免空列。
 *
 * <p>为什么分类里存的是「源内原始下标」而不是显示下标：频道列可能只显示某个分组的子集，
 * 而切台/收藏/记忆都以源内原始下标为准；投影映射由调用方按此列表完成，避免下标错位。
 */
public final class LiveGrouping {

    /** 默认分类名（无分组数据时的兜底）。 */
    public static final String CATEGORY_ALL = "全部频道";
    /** 未标注分组的频道归入此组。 */
    public static final String GROUP_OTHERS = "其他";

    /** 一个分类：名称 + 该分类下要显示的源内频道下标（保持源内顺序）。 */
    public static final class Category {
        public final String name;
        /** 是否为 ⭐ 我的收藏。 */
        public final boolean favourites;
        /** 是否为「最近观看」。 */
        public final boolean recent;
        public final List<Integer> channelIndexes;

        Category(String name, boolean favourites, boolean recent, List<Integer> channelIndexes) {
            this.name = name;
            this.favourites = favourites;
            this.recent = recent;
            this.channelIndexes = channelIndexes;
        }
    }

    private LiveGrouping() {}

    /**
     * 按分组建分类（不含收藏/最近观看）。
     *
     * @param groups 与频道表等长的分组名列表（可空串）
     * @return 真实分组，按首次出现顺序；全部为空则返回单个「全部频道」
     */
    public static List<Category> byGroup(List<String> groups) {
        List<Category> out = new ArrayList<>();
        if (groups == null || groups.isEmpty()) return out;

        Map<String, List<Integer>> buckets = new LinkedHashMap<>();
        for (int i = 0; i < groups.size(); i++) {
            String g = groups.get(i);
            String key = (g == null || g.trim().isEmpty()) ? GROUP_OTHERS : g.trim();
            List<Integer> bucket = buckets.get(key);
            if (bucket == null) {
                bucket = new ArrayList<>();
                buckets.put(key, bucket);
            }
            bucket.add(i);
        }
        // 只有「其他」一个组且它覆盖全部频道 ⇒ 视为无有效分组，退化为全部频道
        if (buckets.size() == 1 && buckets.containsKey(GROUP_OTHERS)) {
            out.add(new Category(CATEGORY_ALL, false, false, buckets.get(GROUP_OTHERS)));
            return out;
        }
        for (Map.Entry<String, List<Integer>> e : buckets.entrySet()) {
            out.add(new Category(e.getKey(), false, false, e.getValue()));
        }
        return out;
    }

    /**
     * 合成完整分类列：⭐收藏 → 最近观看 → 真实分组（或全部频道）。
     *
     * <p>收藏/最近观看只保留**落在当前频道表范围内**的下标，且按频道表顺序输出
     * （遥控器上下移动符合直觉）；不存在的下标直接丢弃（<b>宁缺勿错</b>，
     * 源换过之后旧行号可能已失效）。
     *
     * @param channelCount 当前源频道数
     * @param groups       与频道表等长的分组名（可 null）
     * @param collected    已收藏的源内下标
     * @param recent       最近观看的源内下标（已按时间倒序，本方法按传入顺序输出）
     * @return 分类列表。⭐收藏 / 最近观看**总是占位**（即使为空）——
     *     2026-12-03 真机反馈：空时整个分类消失，用户以为什么都没做；
     *     空态改由频道列显示引导文案（「长按频道加入收藏」）。
     */
    public static List<Category> build(int channelCount, List<String> groups,
                                       Set<Integer> collected, List<Integer> recent) {
        List<Category> out = new ArrayList<>();

        // 空也占位：分类列要能看到这两个入口，否则功能等于不存在
        List<Integer> favs = normalize(collected, channelCount, false);
        out.add(new Category("⭐ 我的收藏", true, false, favs));

        List<Integer> recents = normalize(recent, channelCount, true);
        out.add(new Category("最近观看", false, true, recents));

        List<Category> real = byGroup(groups);
        if (real.isEmpty() && channelCount > 0) {
            List<Integer> all = new ArrayList<>();
            for (int i = 0; i < channelCount; i++) all.add(i);
            out.add(new Category(CATEGORY_ALL, false, false, all));
        } else {
            out.addAll(real);
        }
        return out;
    }

    /**
     * 过滤越界下标并去重。
     *
     * @param keepGivenOrder true = 保持传入顺序（最近观看按时间倒序）；false = 按下标升序
     */
    private static List<Integer> normalize(Iterable<Integer> src, int channelCount,
                                           boolean keepGivenOrder) {
        if (src == null || channelCount <= 0) return new ArrayList<>();
        Set<Integer> seen = new LinkedHashSet<>();
        for (Integer i : src) {
            if (i != null && i >= 0 && i < channelCount) seen.add(i);
        }
        List<Integer> list = new ArrayList<>(seen);
        if (!keepGivenOrder) list.sort(Integer::compareTo);
        return list;
    }
}
