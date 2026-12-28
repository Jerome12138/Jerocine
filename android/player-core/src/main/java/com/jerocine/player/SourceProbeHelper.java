package com.jerocine.player;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.jerocine.player.download.DownloadEngine;
import com.jerocine.player.download.PlaylistSegments;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import java.security.SecureRandom;
import java.security.cert.X509Certificate;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okio.BufferedSource;

/**
 * 后台源测速引擎(buffer-perf 规格 D⑦) — <b>完全不阻塞起播路径</b>: 调用方在起播装载
 * 完成后延迟 5s 才排程本类, 结果经回调回主线程, 择优与自动切换在 PlayerActivity
 * (D⑧ 守卫 + {@link SourceSpeedRanker})。
 *
 * <p>每源: 取「切过去将播放的那一集」URL({@link PlaybackTarget#switchSource} 钳位口径
 * {@code min(curEp, size-1)}, 消「被测的集 ≠ 将播的集」)→ GET(UA 每请求显式
 * {@link PlayerActivity#MEDIA_UA}, D⑨④ 三处同串)→ master 下钻 ≤2 层
 * ({@link DownloadEngine#firstVariantUrl} + {@link PlayerUrls#hasMediaSegments},
 * 与播放/预取同深度)→ 解析媒体清单, 取「靠中间的一片」下完（流式读, 最多
 * {@link SourceSpeedMeasure#SAMPLE_BYTES} 字节, 按 Content-Length 外推）→ 按分片时长
 * 归一到「每 {@link SourceSpeedMeasure#NORMALIZE_SECONDS} 秒内容要多少 ms 下载完」。
 *
 * <p>2026-12-28 口径与 web 端同步（{@code usePlaySpeedTest.measureLine}）：旧口径量
 * 「媒体清单 GET」只有几十 KB、各源都很快差不出量级, 而卡不卡取决于下完一片要多久
 * （实测同集首片 117KB vs 中段 985KB, 片长 2s~8s 不等, 不按片长归一就不可比）。
 * 详情见 {@link SourceSpeedMeasure}。
 *
 * <p>预算与并发: 并行 ≤4(固定池 {@code min(4, 源数)}, 禁 cachedThreadPool ——
 * DownloadEngine OOM 教训红线); 清单阶段 6s 总预算(callTimeout 按剩余预算递减,
 * 钻两层也不超支) + 分片阶段另 8s 预算 + connectTimeout 6s +
 * {@code retryOnConnectionFailure(false)} (计时保真, 死源快速放弃)。
 *
 * <p>client: 新建但 TLS 与播放侧同款(trust-all X509TrustManager + hostnameVerifier
 * 放宽, 镜像 {@code ApiClient.mediaOkhttp} 的传输策略) —— 老设备(Android 6, CA 库停在
 * 2015)不信任现代根证书, 用默认 client 会「播放正常而探测全败」, 恰触发 D⑧ 把好端端的
 * 会话切走。<b>不能</b> newBuilder 复用 mediaOkhttp: 其浏览器 UA 拦截器摘不掉, 而探测
 * 必须 UA 与播放一致。探测批结束即 shutdown 池与 client(对齐 BufferPrefetcher 泄漏教训)。
 *
 * <p>结果经回调交付(会话内存) + 一轮结束由 {@link SourceSpeedReporter} 上报服务端样本; 全程 logcat tag {@code #TAG}。
 * 网络行为依赖真机 —— 不可 JVM 直测面(规格 §4.8), 以码审 + 真机清单覆盖。
 */
final class SourceProbeHelper {

    static final String TAG = "SourceSpeedTest";

    /**
     * 单源总预算(ms): callTimeout/connectTimeout 同值, 死源 6s 内必出结果。
     * <p>2026-12-24 由 3s 放宽到 6s（D⑦ 参数修订）：实测（PC 同出口复现「现在就出发4」
     * 24 源同口径探测）慢源 master+子表两跳串行总耗时 2.4～3.9s 的有 7 条，贴着旧 3s
     * 硬死线上下波动 ⇒ 真机大面积「测速失败」误判（播放侧媒体链 30s 超时无感知，
     * 「能播但测速失败」）。6s 覆盖实测全部慢源（最慢非死源 5.4s TLS 握手）。
     * 批时长代价（2026-12-29 随新口径更新）：单源最坏 = 清单 6s + 分片 8s = 14s ⇒
     * ≈ ceil(源数/并发)×14s（24 源 4 并发 ≈ 84s、LITE 2 并发 ≈ 168s；后台跑不阻塞 UI/换播）。
     */
    private static final long PROBE_BUDGET_MS = 6_000L;
    /**
     * 分片阶段预算(ms)（2026-12-28 新口径）: 下完中间分片的采样字节（最多
     * {@link SourceSpeedMeasure#SAMPLE_BYTES}）。和清单阶段分开计时 —— 死源仍在 6s 内
     * 失败, 慢源多给一点时间把头 256KB 下完, 才量得出真实吞吐。
     * 到点只把已读字节按比例外推（超慢 → 很大的值, 不是「测速失败」）。
     */
    private static final long SEGMENT_BUDGET_MS = 8_000L;
    /** 并行上限(D⑦ 指令拍板 4; 实际取 min(4, 源数))。 */
    private static final int MAX_PARALLEL = 4;

    /**
     * 并行上限按设备档位(2026-12-25, 复用 VisualTier): FULL=4 / LITE=2。
     * 低配机同时开 4 路 TLS 握手 + HTTP 拉取对 CPU/网络都是负担; 2 路只是批次变长(后台跑)。
     */
    static int maxParallelFor(boolean lite) {
        return lite ? 2 : MAX_PARALLEL;
    }

    /** 探测完成回调 — 引擎保证 post 到主线程、恰好一次。 */
    interface Callback {
        void onProbeDone(List<SourceSpeedRanker.Result> results);
    }

    private SourceProbeHelper() {}

    /**
     * 发起一轮探测(异步, 立即返回): 对 {@code sources} 每源各测「将播放集」的
     * 「每 5 秒内容下载耗时」（清单下钻 → 下中间分片采样字节 → 按片长归一, 同 web 口径）,
     * 全部落幕后以源序(results 与 sources 同序同长)回调。
     *
     * <p><b>整批汇总不占用调用线程</b>(终审修复): 唯一调用点 runSourceProbe 在主线程,
     * 若 futures.get() 循环就地执行, 每轮探测会冻结播放页主线程
     * ≈ ceil(源数/4)×14s、防御超时路径最长 18s(挂起输入超 5s 有 ANR 风险), 直接违反
     * D⑦「延迟 5s <b>后台</b>探测(完全不阻塞)」。故整批搬进一根一次性后台编排线程,
     * 本方法调用即返回; 回调仍保证 post 主线程、恰好一次。
     *
     * @param sources        源快照(调用方在排程时刻拷贝; 本类只读)
     * @param currentEpisode 当前集号(每源按切源钳位口径换算将播集)
     * @param currentSourceIndex 当前播放源下标(-1=未知): 该源排到最后测 —— 它正被前台播放
     *                     占用, 测它(下 256KB)会与视频缓冲抢带宽(2026-12-29 口径, 同 web);
     *                     其余源与它带宽各自独立, 无需错峰
     * @param callback       主线程回调
     */
    static void probe(List<PlayerSession.SourceData> sources, int currentEpisode,
                      List<String> curTitles, int currentSourceIndex,
                      Callback callback) {
        final List<PlayerSession.SourceData> srcs =
                (sources == null) ? new ArrayList<>() : sources;
        if (srcs.isEmpty()) {
            postToMain(callback, new ArrayList<SourceSpeedRanker.Result>());
            return;
        }
        // 一次性编排线程(命名对齐 jc-prefetch 惯例): run() 结束线程即终止, 无跨批共享;
        // 进程级节流(SourceProbeThrottle)保证其触发频率 ≤ 1 次/30 分钟, 无线程堆积面
        Thread orchestrator = new Thread(
                () -> runBatch(srcs, currentEpisode, curTitles, currentSourceIndex, callback),
                "jc-source-probe");
        orchestrator.start();
    }

    /** 整批执行(后台编排线程): 提交全部单源任务 → get 汇总 → 回收池/client → post 主线程。 */
    private static void runBatch(List<PlayerSession.SourceData> sources, int currentEpisode,
                                 List<String> curTitles, int currentSourceIndex,
                                 Callback callback) {
        final List<SourceSpeedRanker.Result> results = new ArrayList<>();
        final OkHttpClient client = buildClient();
        final int parallel = maxParallelFor(
                com.jerocine.player.ui.JcVisual.currentTier() == com.jerocine.shell.motion.VisualTier.LITE);
        final ExecutorService pool =
                Executors.newFixedThreadPool(Math.min(parallel, sources.size()));
        try {
            boolean hasCur = currentSourceIndex >= 0 && currentSourceIndex < sources.size();
            // 2026-12-29: 当前源排最后（SourceSpeedMeasure.probeOrder）—— 先跑完其余源,
            // 再单独提交当前源（两段式, 保证它确实是最后一个测的, 不与前台播放抢带宽）
            int[] order = SourceSpeedMeasure.probeOrder(sources.size(), currentSourceIndex);
            int othersCount = hasCur ? order.length - 1 : order.length;
            SourceSpeedRanker.Result[] byIdx = new SourceSpeedRanker.Result[sources.size()];
            List<Future<SourceSpeedRanker.Result>> futures = new ArrayList<>();
            for (int k = 0; k < othersCount; k++) {
                final int idx = order[k];
                futures.add(pool.submit(
                        () -> probeOne(client, sources.get(idx), idx, currentEpisode, curTitles)));
            }
            // 每任务受「清单 6s + 分片 8s」预算硬约束, get 超时纯防御(超时按失败源入列, 不拖死整批)
            for (int k = 0; k < futures.size(); k++) {
                int idx = order[k];
                byIdx[idx] = awaitProbe(futures.get(k), idx);
            }
            if (hasCur) {
                final int idx = currentSourceIndex;
                Future<SourceSpeedRanker.Result> f = pool.submit(
                        () -> probeOne(client, sources.get(idx), idx, currentEpisode, curTitles));
                byIdx[idx] = awaitProbe(f, idx);
            }
            for (int i = 0; i < sources.size(); i++) {
                results.add(byIdx[i] != null ? byIdx[i] : new SourceSpeedRanker.Result(i, false, -1L));
            }
        } catch (Throwable t) {
            // 兜底: 编排线程上的任何意外(理论只剩 client/pool 装配)也不吞回调 ——
            // callback「恰好一次」契约不破, 结果按已收集部分(或空)交付
            Log.w(TAG, "probe batch failed", t);
        } finally {
            // 批结束即回收(D⑦, 对齐「cancel 必须 shutdownNow」泄漏教训口径):
            // 所有任务已 get 归幕, shutdown 不甩任何任务
            pool.shutdown();
            try {
                client.dispatcher().executorService().shutdown();
                client.connectionPool().evictAll();
            } catch (Exception ignore) {
            }
        }
        postToMain(callback, results);
    }

    /** 等一个源任务：get 超时纯防御（按失败源入列, 不拖死整批）。 */
    private static SourceSpeedRanker.Result awaitProbe(
            Future<SourceSpeedRanker.Result> f, int sourceIndex) {
        try {
            return f.get(PROBE_BUDGET_MS + SEGMENT_BUDGET_MS + 4_000L, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            Log.w(TAG, "probe future timeout/cancel, source=" + sourceIndex, e);
            return new SourceSpeedRanker.Result(sourceIndex, false, -1L);
        }
    }

    /**
     * 单源探测: 下完「中间分片」的采样字节, 归一到「每 5 秒内容要多少 ms」（2026-12-28 与 web 同口径）;
     * 任何异常都折成 ok=false 结果, 不外抛。
     */
    private static SourceSpeedRanker.Result probeOne(OkHttpClient client,
                                                     PlayerSession.SourceData src,
                                                     int sourceIndex, int currentEpisode,
                                                     List<String> curTitles) {
        String reason = "";
        boolean ok = false;
        long measuredMs = -1L;
        String probedResolution = "";
        try {
            if (src == null || src.urls == null || src.urls.isEmpty()) {
                throw new IOException("该源无集 URL");
            }
            // 「切过去将播放的那一集」(D⑦): 复用切源钳位, 不另写第二份 coerceIn
            // 「切过去将播放的那一集」(D⑦) —— 与**真换源同口径**（跨源集对齐）:
            // 否则测的是"另一集"的 URL（同源同 CDN，耗时不变，但口径必须一致 —— 用户要求）。
            // strictAuto=false: 探针只取下标, 对不上也要给一个 URL（放行兜底档）。
            int epIdx = PlaybackTarget.switchSourceAligned(
                    sourceIndex, currentEpisode, 0L, curTitles, src.titles, false).getEpisodeIndex();
            String url = src.urls.get(epIdx);
            long deadlineNanos = System.nanoTime() + PROBE_BUDGET_MS * 1_000_000L;
            // master 下钻 ≤2 层(D⑦): 初始 GET + 至多两次 firstVariantUrl 下钻,
            // 全程锁单源 6s 预算(每次 GET 的 callTimeout = 剩余预算)
            byte[] body = httpGet(client, url, deadlineNanos);
            // 分辨率（2026-12-25）：master 清单 #EXT-X-STREAM-INF 的 RESOLUTION=WxH，取最高一档。
            // 每跳都看一眼（多层 master 时更高档可能在下一层）；媒体级清单/无属性 → ""。
            String resolution = PlayerUrls.maxResolution(body);
            for (int hop = 0; hop < 2 && !PlayerUrls.hasMediaSegments(body); hop++) {
                String child = DownloadEngine.firstVariantUrl(body, url);
                if (child == null) throw new IOException("master 清单无子表");
                url = child;
                body = httpGet(client, url, deadlineNanos);
                String hopRes = PlayerUrls.maxResolution(body);
                if (!hopRes.isEmpty()) resolution = higherResolution(resolution, hopRes);
            }
            if (!PlayerUrls.hasMediaSegments(body)) {
                throw new IOException("下钻 2 层仍非媒体清单");
            }
            // —— 分片阶段（2026-12-28 新口径, 同 web）: 解析媒体清单 → 取靠中间的一片 →
            // 下完采样字节 → 按片长归一到「每 5 秒内容多少 ms」。
            String playlistText = new String(body, StandardCharsets.UTF_8);
            List<PlaylistSegments.Segment> segs = PlaylistSegments.parse(playlistText, url);
            PlaylistSegments.Segment seg = SourceSpeedMeasure.pickMiddle(segs);
            if (seg == null) throw new IOException("媒体清单无分片");
            long segDeadlineNanos = System.nanoTime() + SEGMENT_BUDGET_MS * 1_000_000L;
            measuredMs = measureSegment(client, seg, segDeadlineNanos);
            ok = measuredMs > 0;
            if (ok) probedResolution = resolution;
        } catch (Exception e) {
            reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }
        // 只记源名与耗时, 不记 URL(源站清单常带时效签名, 落日志等于扩散凭据 ——
        // 对齐 ErrorDiag/DownloadEngine 的日志脱敏口径)
        Log.i(TAG, "probe source=" + sourceIndex
                + " name=" + (src != null ? src.name : "?")
                + " ok=" + ok + " per5sMs=" + measuredMs
                + (ok ? "" : " reason=" + reason));
        return new SourceSpeedRanker.Result(sourceIndex, ok, ok ? measuredMs : -1L,
                ok ? probedResolution : "");
    }

    /**
     * 分片下载测速（2026-12-28 新口径, 同 web {@code measureSegmentCost}）:
     * 流式读最多 {@link SourceSpeedMeasure#SAMPLE_BYTES} 字节（按 Content-Length 外推整片耗时），
     * 归一到「每 5 秒内容要多少 ms」。读到的字节数 &gt; 0 就算成功（哪怕读到一半超时 ——
     * 超慢源给一个很大的数值, 比「测速失败」更有用）；一个字节都没读到才算失败(抛 IOException)。
     */
    private static long measureSegment(OkHttpClient base, PlaylistSegments.Segment seg,
                                       long deadlineNanos) throws IOException {
        long remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L;
        if (remainingMs <= 0) throw new IOException("分片测速预算耗尽");
        OkHttpClient scoped = base.newBuilder()
                .callTimeout(remainingMs, TimeUnit.MILLISECONDS)
                .build();
        Request.Builder rb = new Request.Builder()
                .url(seg.url)
                .header("User-Agent", PlayerActivity.MEDIA_UA);
        // BYTERANGE 分片（同一文件多个区间）：只取该区间，期望长度就是区间长度
        boolean ranged = seg.byteRangeLength > 0;
        if (ranged) {
            rb.header("Range", "bytes=" + seg.byteRangeOffset + "-"
                    + (seg.byteRangeOffset + seg.byteRangeLength - 1));
        }
        Request req = rb.build();
        long cap = ranged
                ? Math.min(SourceSpeedMeasure.SAMPLE_BYTES, seg.byteRangeLength)
                : SourceSpeedMeasure.SAMPLE_BYTES;
        long t0 = System.nanoTime();
        long bytes = 0;
        long total = -1;
        IOException err = null;
        Response resp = null;
        try {
            resp = scoped.newCall(req).execute();
            if (!resp.isSuccessful() || resp.body() == null) {
                throw new IOException("HTTP " + resp.code());
            }
            total = ranged ? seg.byteRangeLength : resp.body().contentLength();
            BufferedSource src = resp.body().source();
            byte[] buf = new byte[64 * 1024];
            while (bytes < cap) {
                int want = (int) Math.min(buf.length, cap - bytes);
                int n = src.read(buf, 0, want);
                if (n <= 0) break;
                bytes += n;
            }
        } catch (IOException e) {
            err = e;
        } finally {
            if (resp != null) resp.close();
        }
        if (err != null && bytes <= 0) throw err;   // 一个字节都没读到 = 失败
        long elapsedMs = Math.max(1L, (System.nanoTime() - t0) / 1_000_000L);
        return SourceSpeedMeasure.normalize(elapsedMs, bytes, total, seg.durationSeconds);
    }

    /**
     * 带 deadline 的 GET: callTimeout = 剩余预算(钻两层也不超支单源 6s)。
     * UA 每请求显式(D⑨④: 与播放侧 {@link PlayerActivity#MEDIA_UA} 同串)。
     */
    private static byte[] httpGet(OkHttpClient base, String url, long deadlineNanos)
            throws IOException {
        long remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L;
        if (remainingMs <= 0) throw new IOException("单源探测预算耗尽");
        // newBuilder 共享连接池, 只覆写本请求的总时限
        OkHttpClient scoped = base.newBuilder()
                .callTimeout(remainingMs, TimeUnit.MILLISECONDS)
                .build();
        Request req = new Request.Builder()
                .url(url)
                .header("User-Agent", PlayerActivity.MEDIA_UA)
                .build();
        try (Response resp = scoped.newCall(req).execute()) {
            if (!resp.isSuccessful() || resp.body() == null) {
                throw new IOException("HTTP " + resp.code());
            }
            return resp.body().bytes();
        }
    }

    /**
     * 探测专用 client(每批一个, 用毕 shutdown): TLS 与播放侧同款(trust-all +
     * hostnameVerifier 放宽, 镜像 ApiClient.mediaOkhttp —— 不能 newBuilder 复用,
     * 其浏览器 UA 拦截器摘不掉); 计时保真三件套: callTimeout/connectTimeout 6s +
     * retryOnConnectionFailure(false)。
     */
    private static OkHttpClient buildClient() {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectTimeout(PROBE_BUDGET_MS, TimeUnit.MILLISECONDS)
                .callTimeout(PROBE_BUDGET_MS, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .followRedirects(true)
                .followSslRedirects(true);
        try {
            X509TrustManager trustAll = new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            };
            SSLContext ssl = SSLContext.getInstance("TLS");
            ssl.init(null, new TrustManager[]{trustAll}, new SecureRandom());
            builder.sslSocketFactory(ssl.getSocketFactory(), trustAll)
                    .hostnameVerifier((hostname, sslSession) -> true);
        } catch (Exception e) {
            // TLS 放宽装配失败(理论罕见): 退回系统默认校验 —— 老设备可能探测全败,
            // 熔断兜底, 不会误切(D⑧ margin/守卫仍在)
            Log.w(TAG, "trust-all TLS unavailable, fallback to system defaults", e);
        }
        return builder.build();
    }

    private static void postToMain(Callback callback, List<SourceSpeedRanker.Result> results) {
        new Handler(Looper.getMainLooper()).post(() -> callback.onProbeDone(results));
    }

    /** 两个「宽x高」分辨率串取像素更多的那个（解析不了的视为无效；并列保留 a）。 */
    static String higherResolution(String a, String b) {
        long pa = resolutionPixels(a);
        long pb = resolutionPixels(b);
        return pb > pa ? b : a;
    }

    /** 「宽x高」→ 像素数；解析不了返回 0。 */
    static long resolutionPixels(String res) {
        if (res == null) return 0;
        int x = res.indexOf('x');
        if (x <= 0 || x >= res.length() - 1) return 0;
        try {
            long w = Long.parseLong(res.substring(0, x));
            long h = Long.parseLong(res.substring(x + 1));
            return (w > 0 && h > 0) ? w * h : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
