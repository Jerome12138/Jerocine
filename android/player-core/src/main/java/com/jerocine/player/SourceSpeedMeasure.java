package com.jerocine.player;

import java.util.List;

/**
 * 源测速口径（2026-12-28）—— 与 web 端 {@code usePlaySpeedTest.measureLine} 同口径：
 * 「中间分片整片下完看清耗时 → 按分片时长归一到每 {@link #NORMALIZE_SECONDS} 秒内容」。
 *
 * <p>为什么不再量「媒体清单 GET」：清单只有几十 KB，各源都很快、差不出量级，
 * 而播放卡不卡取决于**下完一片要多久**；实测同集首片 117KB vs 中段 985KB、
 * 片长从 2s 到 8s 不等，不按片长归一就会把「片长」的源和「片短」的源放在同一把尺上。
 *
 * <p>纯函数无 Android 依赖（JVM 可测）。
 */
public final class SourceSpeedMeasure {

    /** 归一口径：每 5 秒内容（与 web PER_SECONDS 一致）。 */
    public static final int NORMALIZE_SECONDS = 5;

    /** 单片最多采样字节：大分片只读前 256KB，按 Content-Length 外推整片耗时，省流量（与 web 一致）。 */
    public static final int SAMPLE_BYTES = 256 * 1024;

    private SourceSpeedMeasure() {}

    /**
     * 取「靠中间的一片」当样本：参考 web {@code pickMeasureSegment}（{@code floor(n/2)}）。
     * 首片常偏小偏短且最常被边缘缓存，中间段才代表正式播放。
     */
    public static <T> T pickMiddle(List<T> list) {
        if (list == null || list.isEmpty()) return null;
        return list.get(list.size() / 2);
    }

    /**
     * 探测顺序（2026-12-29 用户口径, 同 web {@code orderSourcesForMeasure}）：**当前源排最后**。
     *
     * <p>当前源正在前台播放/缓冲，测它（下 256KB）会与视频缓冲抢同一条链路 → 延后到其它源都
     * 测完再测；其它源与当前源带宽各自独立（瓶颈在源侧不在端侧网速），无需错峰。
     *
     * @param count        源总数
     * @param currentIndex 当前播放源下标（越界/负数 = 没有当前源 → 原序）
     * @return 长度 count 的下标数组：非当前源保持原序在前，当前源在最后
     */
    public static int[] probeOrder(int count, int currentIndex) {
        if (count <= 0) return new int[0];
        boolean hasCur = currentIndex >= 0 && currentIndex < count;
        int[] out = new int[count];
        int k = 0;
        for (int i = 0; i < count; i++) {
            if (hasCur && i == currentIndex) continue;
            out[k++] = i;
        }
        if (hasCur) out[k] = currentIndex;
        return out;
    }

    /**
     * 把「读到的采样字节耗时」折算成「每 5 秒内容需要多少 ms 下载完」（越小越有余量）。
     *
     * @param elapsedMs  读采样字节的实际耗时（ms）
     * @param bytes      实际读到字节数
     * @param totalBytes 整片字节数（Content-Length；未知/≤0 传 -1）
     * @param segSeconds 分片时长（秒；未知/≤0 时按 {@link #NORMALIZE_SECONDS} 当作一片）
     * @return 归一到每 5 秒内容的 ms；失败（字节 ≤ 0）返回 -1
     */
    public static long normalize(long elapsedMs, long bytes, long totalBytes, double segSeconds) {
        if (bytes <= 0) return -1L;
        long fullMs = (totalBytes > 0 && totalBytes > bytes)
                ? Math.round(elapsedMs * ((double) totalBytes / bytes))
                : elapsedMs;
        double dur = segSeconds > 0 ? segSeconds : NORMALIZE_SECONDS;
        double per5 = fullMs * NORMALIZE_SECONDS / dur;
        return Math.max(1L, Math.round(per5));
    }

    /** 展示文案：折成「每秒内容的 ms 数」并简写 —— {@code 1048} → {@code 210ms}
     *  （与 web 同格式；2026-12-28 用户口径：只写 Nms，不写「/每秒」；下限 1ms；
     *  ≥1000ms 改显示秒并保留一位小数: 6526 → 1305 → {@code 1.3s}）。 */
    public static String label(long per5sMs) {
        long perSec = Math.max(1L, Math.round(per5sMs / (double) NORMALIZE_SECONDS));
        if (perSec >= 1000L) {
            return String.format(java.util.Locale.US, "%.1fs", perSec / 1000.0);
        }
        return perSec + "ms";
    }
}
