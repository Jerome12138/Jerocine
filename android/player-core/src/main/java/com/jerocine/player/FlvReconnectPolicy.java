package com.jerocine.player;

import androidx.media3.common.PlaybackException;

/**
 * FLV（渐进式）直播的断流重连与解析失败降级判定（纯逻辑，无 Android 依赖，JVM 可测）。
 *
 * <p>为什么必须自研：HLS 的容错靠「按分片续拉」天然具备，FLV 是**单条长连接**——
 * 上游一断，整条连接就废了，只能整条重开。不重连的表现就是「黑屏不动」。
 *
 * <p>两条判定分工明确、互不重叠：
 * <ul>
 *   <li>{@link #isLiveDisconnect} —— 连接层断开（EOF/网络类）。**原地重连**即可续上；</li>
 *   <li>{@link #isParseFailure} —— 容器解析不了（后缀判错或源换了封装）。**一次性降级**为
 *       Progressive（对 HLS 判定失败的「无后缀 FLV」也靠它救回来）。</li>
 * </ul>
 *
 * <p>重连必须限次 + 退避：上游真挂了的时候，无节制重试只会把电量、带宽和日志一起烧掉。
 * 闸门语义见 {@link Gate}：3 次 / 60s 窗口，间隔 1s→2s→4s。
 */
public final class FlvReconnectPolicy {

    /** 窗口内最多重连次数。 */
    public static final int MAX_ATTEMPTS = 3;
    /** 限次窗口：覆盖常见的一次短暂抖动。 */
    public static final long WINDOW_MS = 60_000L;
    /** 退避表：第 1/2/3 次重连前分别等待 1s / 2s / 4s。 */
    private static final long[] BACKOFF_MS = {1_000L, 2_000L, 4_000L};

    private FlvReconnectPolicy() {}

    /**
     * 是否属于「连接断了、重开就能续上」的错误。
     *
     * <p>media3 1.4.1 **没有** ERROR_CODE_IO_EOF：FLV 直播上游断开通常表现为
     * {@code IO_UNSPECIFIED} + 原因链里的 {@code EOFException} / {@code IOException}
     * （经 Loader 包成 UnexpectedLoaderException），所以这里既看错误码也看原因链。
     *
     * <p>刻意**不含** {@code IO_READ_POSITION_OUT_OF_RANGE}（定位错误，重连治不了）
     * 与 HTTP 4xx（版权/鉴权，重连只会再挨一次拒绝）。
     */
    public static boolean isLiveDisconnect(int errorCode, Throwable cause) {
        switch (errorCode) {
            case PlaybackException.ERROR_CODE_IO_UNSPECIFIED:
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED:
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT:
                return true;
            default:
                break;
        }
        for (Throwable t = cause; t != null; t = t.getCause()) {
            if (t instanceof java.io.EOFException) {
                return true;
            }
        }
        return false;
    }

    /**
     * 是否属于「容器/清单解析不了」—— 用于 HLS→Progressive 的一次性降级。
     *
     * <p>无后缀其实是 FLV 的源会走到这里：HLS 工厂解析失败 → 降级 Progressive 后能播。
     */
    public static boolean isParseFailure(int errorCode, Throwable cause) {
        if (errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                || errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED) {
            return true;
        }
        for (Throwable t = cause; t != null; t = t.getCause()) {
            String name = t.getClass().getSimpleName();
            if ("ParserException".equals(name)
                    || "UnrecognizedInputFormatException".equals(name)) {
                return true;
            }
        }
        return false;
    }

    /** 第 attempt 次（1 起）重连前的等待毫秒；越界按最后一次退避。 */
    public static long backoffMs(int attempt) {
        if (attempt <= 0) return BACKOFF_MS[0];
        int i = Math.min(attempt, BACKOFF_MS.length) - 1;
        return BACKOFF_MS[i];
    }

    /**
     * 重连闸门：3 次 / 60s 窗口，消耗式。调用方以单调时钟喂 {@code nowMs}。
     *
     * <p>语义与 {@link PlayerLiveErrorPolicy.RecoveryGate} 保持一致（超窗即开新窗重置额度）；
     * 额外返回「本次应等待多久」，因为 FLV 需要退避而不是立刻重开。
     */
    public static final class Gate {

        private int usedInWindow;
        private long windowStartMs = -1L;

        /**
         * @return ≥0 = 允许重连，值为退避等待毫秒；-1 = 窗口内额度用尽，交给报错路径
         */
        public synchronized long tryAcquire(long nowMs) {
            if (windowStartMs < 0 || nowMs - windowStartMs >= WINDOW_MS) {
                windowStartMs = nowMs;
                usedInWindow = 1;
                return backoffMs(1);
            }
            if (usedInWindow >= MAX_ATTEMPTS) {
                return -1L; // 页面内额度用尽，不再累加，交给报错路径
            }
            usedInWindow++;
            return backoffMs(usedInWindow);
        }

        /** 播放正常后调用：清空窗口，让下一次抖动重新拥有完整额度。 */
        public synchronized void reset() {
            windowStartMs = -1L;
            usedInWindow = 0;
        }
    }
}
