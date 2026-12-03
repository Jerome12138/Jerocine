package com.jerocine.player;

/**
 * 直播播放器的落点决策（纯逻辑，静态、无状态）。
 *
 * <p>历史沿革：2026-11-07 曾拍板「←→ 双击才换源、单击只提示防误触」，据此在本类里实现过
 * 有状态的 {@code onSourceKey} 双击判定；2026-12-03 晚间定稿改为「←→ 与 ↑↓ 一样切台，
 * 换源只在浮层源列按 OK」，双击换源的判定与状态随之删除（不要再加回来）。
 * 本类现在只剩两条纯函数：切台步进、换源后的频道序号钳制。
 */
final class LiveKeyPolicy {

    private LiveKeyPolicy() {
    }

    /**
     * 直播切台步进: 返回 {@code index + delta}, 钳制到 {@code [0, size-1]}。
     *
     * <p>2026-11-07 用户拍板: 直播切台不回绕, 到头停住 ——
     * 首台再 ← 停在 0、末台再 → 停在 size-1, 不做环形回绕。
     */
    static int stepChannel(int index, int delta, int size) {
        if (size <= 0) return 0;
        int next = index + delta;
        if (next < 0) return 0;
        if (next > size - 1) return size - 1;
        return next;
    }

    /**
     * 换源后的频道序号: 保留当前频道序号, 钳制进新源频道表的 {@code [0, newSize-1]} 返回。
     *
     * <p>2026-11-07 用户拍板: 直播换源不改选台位置 —— 新源频道数可能更少, 越界钳到最后一项;
     * 与 VOD {@link PlaybackTarget#switchSource} 同思路(保留序号, 越界钳制)。
     */
    static int channelIndexForNewSource(int currentIndex, int newSize) {
        if (newSize <= 0) return 0;
        if (currentIndex < 0) return 0;
        if (currentIndex > newSize - 1) return newSize - 1;
        return currentIndex;
    }
}
