package com.jerocine.player;

/**
 * 直播源「连续失败 → 自动换源」的决策层（2026-12-15，纯逻辑可单测）。
 *
 * ## 为什么要有
 *
 * 一个直播源整体不可用时（典型两类）：
 *
 * 1. **上游拒绝**：咪咕把本客户端版本拉黑（`401 BLACK_APP_OR_TERMINAL`）——
 *    这个源上**每一个频道**都会立刻失败，换台也没用；
 * 2. **源站宕机**：Free-TV 的 `74.91.26.218:82` 主机连不上，全表频道同命。
 *
 * 原来端侧只会「提示一下」然后停在原地 —— 用户得自己记得按 ← 唤出源列手动换源，
 * 而遥控器上这是三步操作。
 *
 * **但最终不自动切走（2026-12-15 用户定案）**：改成「弹窗问一句，用户按确认才切」。
 * 自动切走会打断用户原本的意图（他可能就想守着这个台，或正准备自己换台），
 * 而遥控器上"回答一个是/否"比"发现被切走了再切回来"便宜得多。
 *
 * ## 但自动换源必须克制（不然就成了「乱跳」）
 *
 * 所以这里把门槛写死成两类，并把"谁算失败"交给调用方声明：
 *
 * - **终态拒绝**（版权受限 / 客户端被拉黑）：**1 次**即可换源。
 *   它是客户端级事实，同一源上再试一次必然同样失败，等下去纯浪费用户时间。
 * - **网络类失败**：**连续 3 次**才换。单个频道 404/超时很常见（源站部分频道坏），
 *   一次失败就换源会让正常可看的源被误判。
 *
 * 目标源是「下一个还没被判定失败的源」，按顺序轮转；**全部源都失败**时返回 null，
 * 由调用方收尾（提示用户：所有直播源暂不可用）。这样最多轮完一圈，不会无限循环。
 */
public final class LiveSourceFailover {

    /** 网络类失败连续多少次才认定「这个源不行了」。 */
    static final int NETWORK_FAILURE_THRESHOLD = 3;

    /** 终态拒绝只要 1 次 —— 客户端级事实，再试必然同样结果。 */
    static final int TERMINAL_FAILURE_THRESHOLD = 1;

    /** 每个源已累计的「连续」失败次数（成功即清零）。key = 源下标。 */
    private final java.util.Map<Integer, Integer> failures = new java.util.HashMap<>();

    /** 已被判定不可用的源（不再作为换源目标）。 */
    private final java.util.Set<Integer> dead = new java.util.LinkedHashSet<>();

    /** 记录一次失败；返回 true 表示「这个源现在该被判定不可用了」。 */
    public boolean recordFailure(int sourceIndex, boolean terminal) {
        int n = failures.getOrDefault(sourceIndex, 0) + 1;
        failures.put(sourceIndex, n);
        int threshold = terminal ? TERMINAL_FAILURE_THRESHOLD : NETWORK_FAILURE_THRESHOLD;
        if (n >= threshold) {
            dead.add(sourceIndex);
            return true;
        }
        return false;
    }

    /** 播放成功（有画面/READY）：清零该源的连续失败计数，并撤销"不可用"判定。 */
    public void recordSuccess(int sourceIndex) {
        failures.remove(sourceIndex);
        dead.remove(sourceIndex);
    }

    public boolean isDead(int sourceIndex) {
        return dead.contains(sourceIndex);
    }

    public int failureCount(int sourceIndex) {
        return failures.getOrDefault(sourceIndex, 0);
    }

    /**
     * 找下一个可用源。
     *
     * @param current 当前源下标
     * @param total   源总数
     * @return 下一个未判定失败的源下标（从 current+1 开始轮转）；没有则 null
     */
    public Integer nextSourceIndex(int current, int total) {
        if (total <= 0) return null;
        for (int step = 1; step <= total; step++) {
            int idx = (current + step) % total;
            if (!dead.contains(idx)) return idx;
        }
        return null;
    }

    /** 是否所有源都被判定不可用（调用方据此给"全部不可用"的最终提示）。 */
    public boolean allDead(int total) {
        if (total <= 0) return false;
        for (int i = 0; i < total; i++) {
            if (!dead.contains(i)) return false;
        }
        return true;
    }

    public void reset() {
        failures.clear();
        dead.clear();
    }
}