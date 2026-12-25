package com.jerocine.player;

/**
 * 弹幕时钟锚点（纯逻辑，2026-12-25 M1）。
 *
 * <p>DFM 内部按系统真实时间走时间轴，播放器侧（ExoPlayer）在倍速 ≠ 1.0 / 手动 seek 后
 * 会与它漂移。用「锚点集（播放器位置, 真实时刻）」线性外推估算当前 DFM 时间，
 * 估算与播放器位置偏差超阈值时判定需要 seekTo 校准（seekTo 会清屏重排，须防抖）。
 */
final class DanmuClock {

    /** 偏差超过该值才 seek 校准（DFM seekTo 清屏，阈值太小会频闪）。 */
    static final long SEEK_THRESHOLD_MS = 1200;

    private long anchorPosMs;
    private long anchorRealMs;

    void reset(long posMs, long nowMs) {
        anchorPosMs = posMs;
        anchorRealMs = nowMs;
    }

    /**
     * 判断当前是否需要 seek 校准。
     *
     * @param playerPosMs 播放器当前位置
     * @param playing     播放器是否在播（暂停时 DFM 时钟也停，恒重锚不 seek）
     * @param nowMs       当前真实时刻（SystemClock.elapsedRealtime 口径）
     * @return true = 调用方应执行 view.seekTo(playerPosMs)
     */
    boolean needsSeek(long playerPosMs, boolean playing, long nowMs) {
        if (!playing) {
            reset(playerPosMs, nowMs);
            return false;
        }
        long estimate = anchorPosMs + (nowMs - anchorRealMs);
        if (Math.abs(estimate - playerPosMs) > SEEK_THRESHOLD_MS) {
            reset(playerPosMs, nowMs);
            return true;
        }
        return false;
    }
}
