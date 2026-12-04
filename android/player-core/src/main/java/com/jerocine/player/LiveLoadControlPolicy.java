package com.jerocine.player;

/**
 * 直播 DefaultLoadControl 缓冲参数（纯函数，无 Android 依赖，JVM 可测）。
 *
 * <p>M2 起播优化：<b>起播阈值 1.5s → 1.0s</b>，其余保持改造前直播装配值不变。
 *
 * <pre>
 *   参数                       值        说明
 *   minBufferMs              20_000    直播滑窗稳态缓冲，不变
 *   maxBufferMs              60_000    上限，不变（不放大，避免堆顶格同步放大）
 *   bufferForPlaybackMs       1_000    ★ 起播门槛，1.5s → 1.0s
 *   afterRebufferMs           2_500    重缓冲门槛，**不变**（更低会让直播抖动频繁卡顿）
 *   backBufferMs             30_000    回看缓冲，不变
 * </pre>
 *
 * <p>设计取舍：只降「起播」不降「重缓冲」—— 切台首帧是用户主动操作、值得快；
 * 网络抖动后的恢复若也放宽，会把短暂花屏变成频繁启停，体验更差。
 */
public final class LiveLoadControlPolicy {

    /** 直播默认参数（M2 定稿）。 */
    public static final LiveLoadControlPolicy LIVE = new LiveLoadControlPolicy(
            20_000, 60_000, 1_000, 2_500, 30_000);

    private final int minBufferMs;
    private final int maxBufferMs;
    private final int bufferForPlaybackMs;
    private final int bufferForPlaybackAfterRebufferMs;
    private final int backBufferMs;

    private LiveLoadControlPolicy(int minBufferMs, int maxBufferMs,
                                  int bufferForPlaybackMs,
                                  int bufferForPlaybackAfterRebufferMs,
                                  int backBufferMs) {
        this.minBufferMs = minBufferMs;
        this.maxBufferMs = maxBufferMs;
        this.bufferForPlaybackMs = bufferForPlaybackMs;
        this.bufferForPlaybackAfterRebufferMs = bufferForPlaybackAfterRebufferMs;
        this.backBufferMs = backBufferMs;
    }

    public int minBufferMs() { return minBufferMs; }

    public int maxBufferMs() { return maxBufferMs; }

    public int bufferForPlaybackMs() { return bufferForPlaybackMs; }

    public int bufferForPlaybackAfterRebufferMs() { return bufferForPlaybackAfterRebufferMs; }

    public int backBufferMs() { return backBufferMs; }
}
