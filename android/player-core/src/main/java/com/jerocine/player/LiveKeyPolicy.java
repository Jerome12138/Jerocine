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
     * <p>单次步进**不回绕**：首台再 ← 停在 0、末台再 → 停在 size-1。
     * 之所以不在本函数里绕，是因为回绕要「两连按」确认（见 {@link BoundaryWrap}）——
     * 一次按压就绕会让人以为漏看了中间的台，长按 ↓ 更是会一路滑到头立刻跳回开头。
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

    /**
     * 到头/到尾之后的「两连按换向」判定（2026-12-04 用户要求把切台做成环）。
     *
     * <p>语义：在最后一个频道再按 ↓（或第一个再按 ↑）时**第一下只提示不动**，
     * 紧接着同向再按一下才环到另一端 —— 既保留「到头有反馈」的既有口径，
     * 又避免长按 ↓ 一路滑到底后瞬间跳回开头（那会让人以为看错了台）。
     *
     * <p>超过 {@link #WINDOW_MS} 就重新从第一下计数：隔一会儿再按，多半是用户
     * 又走到边界想看提示，而不是真要环回去。
     */
    static final class BoundaryWrap {
        /** 同一个方向上两次按键的最大间隔；超时则重新计数。 */
        static final long WINDOW_MS = 2500L;

        private int lastDelta;
        private long lastAtMs = -1L;

        /**
         * 记一次「撞边界」。
         *
         * @return true = 这是同方向窗口内的第二下，调用方应环回另一端
         */
        synchronized boolean wrapOnSecondPress(int delta, long nowMs) {
            boolean sameDir = delta == lastDelta;
            boolean within = lastAtMs >= 0 && nowMs - lastAtMs <= WINDOW_MS;
            if (sameDir && within) {
                clear();
                return true;
            }
            lastDelta = delta;
            lastAtMs = nowMs;
            return false;
        }

        /** 正常切台成功后清空：否则下次撞边界会被上一轮残留的按键当成「第一下」。 */
        synchronized void clear() {
            lastDelta = 0;
            lastAtMs = -1L;
        }
    }
}
