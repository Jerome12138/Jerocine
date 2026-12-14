package com.jerocine.player;

/**
 * 「近期是否真的卡过」的证据窗口（2026-12-14）。
 *
 * 背景：自动换源有两条路径 ——
 * 1. **卡顿看门狗**：连续缓冲 ≥12s 才触发，还有每集 2 次上限 + 30s 冷却。这是「确实卡了才切」，没问题。
 * 2. **测速探针完成**：定时跑完一轮测速就择优切换，**不管用户此刻卡不卡**。
 *    用户反馈「明明当前不卡也会自动切，逻辑太过频繁」，指的就是第 2 条。
 *
 * 处置：第 2 条只在「近期确实卡过」时才允许主动切；否则只把测速结果存下来
 * （看门狗触发时复用同一份，不二次探测），完全不打扰正在顺畅播放的用户。
 *
 * 单抽成纯函数是为了可测：`now - lastStallAt` 的边界（0 / 刚好等于窗口 / 超出）容易写错。
 */
public final class StallEvidence {

    /**
     * 证据窗口：2 分钟。
     *
     * 取 2 分钟的理由：看门狗冷却 30s、每集上限 2 次 —— 一轮卡顿在两个冷却周期内的余波就该过去；
     * 再放宽会让「很久以前卡过一次」变成永久允许主动切，等于没限制。
     */
    public static final long WINDOW_MS = 120_000L;

    private StallEvidence() {
    }

    /**
     * @param lastStallAtMs 最近一次进入卡顿计时的时刻（elapsedRealtime）；0/负 = 从未卡过
     * @param nowMs         当前时刻（elapsedRealtime）
     * @return true = 窗口内确实卡过，允许因测速结果主动换源
     */
    public static boolean fresh(long lastStallAtMs, long nowMs) {
        return fresh(lastStallAtMs, nowMs, WINDOW_MS);
    }

    /** 同上，窗口可指定（测试用） */
    public static boolean fresh(long lastStallAtMs, long nowMs, long windowMs) {
        if (lastStallAtMs <= 0L) return false;
        long age = nowMs - lastStallAtMs;
        // 时钟回拨/异常时不放行（宁可不动）
        if (age < 0L) return false;
        return age <= windowMs;
    }
}