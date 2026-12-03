package com.jerocine.player;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.ResolvingDataSource;
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.extractor.DefaultExtractorsFactory;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 媒体源分派工厂（FLV 阶段 0）。
 *
 * <p>按 {@link JcSourceKind#decide(String)} 的判定，把每个 {@link MediaItem} 交给
 * HLS 或 Progressive 工厂。**判据只写一份**（纯函数 + 单测），这里只做转发。
 *
 * <p>两条硬约束（见方案 §3.1）：
 * <ul>
 *   <li><b>无后缀 / m3u8 一律走 HLS</b> —— 现网大量「无后缀但返回 m3u8」的源，
 *       改成嗅探会把它们全部打断；</li>
 *   <li><b>非 HLS 不入 SimpleCache</b> —— 直播 FLV/TS 是无限流，写盘会无限增长。
 *       调用方传入的 progressive 数据源必须是不带 CacheDataSource 的纯 OkHttp 栈。</li>
 * </ul>
 *
 * <p>DRM / LoadError 策略同时下发到两个子工厂：ExoPlayer.Builder 会对本工厂调用这两处
 * setter，不下发就丢了（HLS 侧原本是直接挂在 HlsMediaSource.Factory 上的）。
 */
@UnstableApi
public final class JcMediaSourceFactory implements MediaSource.Factory {

    private final MediaSource.Factory hlsFactory;
    private final MediaSource.Factory progressiveFactory;
    /**
     * 咪咕 HLS 专用（无广告过滤）工厂。migu 清单形态与常规 IPTV 不同，
     * 走过滤链路有误删分片的风险；为 null 时退回 {@link #hlsFactory}。
     */
    @Nullable
    private MediaSource.Factory hlsNoFilterFactory;

    /** 咪咕解析器（可选）：只用来查「该频道是否已回落 HLS」。 */
    @Nullable
    private MiguResolver miguResolver;
    /**
     * 一次性降级名单：解析失败（如「无后缀其实是 FLV」）后由宿主把该地址记进来，
     * 重载时强制走 Progressive。**按地址匹配**（不改写 URL —— 签名地址加参数会失效）。
     */
    private final Set<String> forcedProgressive = Collections.synchronizedSet(new HashSet<>());

    public JcMediaSourceFactory(MediaSource.Factory hlsFactory,
                               DataSource.Factory progressiveDataSourceFactory) {
        this.hlsFactory = hlsFactory;
        // DefaultExtractorsFactory 内置 FLV / TS / MP4 / MKV 等容器嗅探，正是我们要的能力：
        // 判据用后缀（保守），容器解析交给 extractor（准确）。
        this.progressiveFactory = new ProgressiveMediaSource.Factory(
                progressiveDataSourceFactory, new DefaultExtractorsFactory());
    }

    /** 注入咪咕解析器（可选）：回落 HLS 后，媒体源类型要跟着变。 */
    public JcMediaSourceFactory withMiguResolver(@Nullable MiguResolver resolver) {
        this.miguResolver = resolver;
        return this;
    }

    /** 设置咪咕专用 HLS 工厂（可选）。 */
    public JcMediaSourceFactory withMiguHlsFactory(@Nullable MediaSource.Factory factory) {
        this.hlsNoFilterFactory = factory;
        return this;
    }

    @Override
    public MediaSource.Factory setDrmSessionManagerProvider(DrmSessionManagerProvider provider) {
        hlsFactory.setDrmSessionManagerProvider(provider);
        progressiveFactory.setDrmSessionManagerProvider(provider);
        if (hlsNoFilterFactory != null) hlsNoFilterFactory.setDrmSessionManagerProvider(provider);
        return this;
    }

    @Override
    public MediaSource.Factory setLoadErrorHandlingPolicy(LoadErrorHandlingPolicy policy) {
        hlsFactory.setLoadErrorHandlingPolicy(policy);
        progressiveFactory.setLoadErrorHandlingPolicy(policy);
        if (hlsNoFilterFactory != null) hlsNoFilterFactory.setLoadErrorHandlingPolicy(policy);
        return this;
    }

    @Override
    public int[] getSupportedTypes() {
        // 本工厂自己按 URI 分派，不看 content type；两类都声明，避免被 Builder 判为不支持。
        return new int[] {C.CONTENT_TYPE_OTHER, C.CONTENT_TYPE_HLS};
    }

    @Override
    public MediaSource createMediaSource(MediaItem mediaItem) {
        String uri = uriOf(mediaItem);
        if (MiguResolver.isMiguUri(uri)) {
            // 封装的**真实**归属以解析器为准：虚拟地址里的 f 可能与回落后的实际封装不一致
            // （FLV 起播失败 → 改用 f=hls 重签，但 MediaItem 的地址串还是 f=flv）。
            // 只按虚拟地址判类型的话，会把 m3u8 喂给 FLV 解封装器，必然失败。
            boolean forced = miguResolver != null && miguResolver.isForcedHls(MiguResolver.pidOf(uri));
            boolean useHls = effectiveKind(uri, forced) == JcSourceKind.Kind.HLS;
            if (useHls) {
                return (hlsNoFilterFactory != null ? hlsNoFilterFactory : hlsFactory)
                        .createMediaSource(mediaItem);
            }
            return progressiveFactory.createMediaSource(mediaItem);
        }
        return factoryFor(uri).createMediaSource(mediaItem);
    }

    /** 取媒体项地址；缺 localConfiguration（如纯占位项）按 HLS 处理，保持改造前行为。 */
    private static String uriOf(MediaItem mediaItem) {
        if (mediaItem == null || mediaItem.localConfiguration == null
                || mediaItem.localConfiguration.uri == null) {
            return "";
        }
        return mediaItem.localConfiguration.uri.toString();
    }

    /**
     * 把某个地址标记为「强制 Progressive」（HLS 解析失败后的一次性降级用）。
     * 幂等；同一会话内重复标记无副作用。
     */
    public void forceProgressive(@Nullable String uri) {
        if (uri != null && !uri.isEmpty()) {
            forcedProgressive.add(uri);
        }
    }

    /** 测试/会话重置用：清空降级名单。 */
    public void clearForcedProgressive() {
        forcedProgressive.clear();
    }

    /** 该地址是否已被强制降级（宿主用于「降级只做一次」判定）。 */
    public boolean isForcedProgressive(@Nullable String uri) {
        return uri != null && forcedProgressive.contains(uri);
    }

    /** 分派（包内可见，便于单测直接断言选中的是哪个子工厂）。 */
    MediaSource.Factory factoryFor(String uri) {
        if (isForcedProgressive(uri)) return progressiveFactory;
        return JcSourceKind.decide(uri) == JcSourceKind.Kind.PROGRESSIVE
                ? progressiveFactory : hlsFactory;
    }

    /**
     * 把数据源包成「咪咕虚拟地址 → 真实地址」的惰性解析层。
     *
     * <p>选 ResolvingDataSource 而不是「切台前先解析」（方案 §5.2）：解析发生在 loader 线程，
     * 切台/重试/换源全部自动覆盖，UI 与 PlayerSession 零改动；代价是错误表现为 IO 错误
     * （首期接受，见方案 §9 R4）。
     *
     * <p>非 migu 地址原样放行（HLS 的分片地址已是真实地址，不会重复进这里）。
     */
    public static DataSource.Factory wrapMigu(DataSource.Factory base, @Nullable MiguResolver resolver) {
        if (resolver == null) return base;
        return new ResolvingDataSource.Factory(base, (DataSpec spec) -> {
            String u = spec.uri.toString();
            if (!MiguResolver.isMiguUri(u)) return spec;
            return spec.withUri(android.net.Uri.parse(resolver.resolve(u)));
        });
    }

    /**
     * 有效封装判定：**回落状态优先于地址串**。
     * 纯函数，便于单测（把「m3u8 被喂给 FLV 解封装器」这类错配钉死）。
     */
    static JcSourceKind.Kind effectiveKind(String uri, boolean forcedHls) {
        if (forcedHls) return JcSourceKind.Kind.HLS;
        return JcSourceKind.decide(uri);
    }

    /** 测试用：取被判为 Progressive 的子工厂类型名（避免测试依赖具体实现类）。 */
    @Nullable
    static String kindOf(String uri) {
        return JcSourceKind.decide(uri).name();
    }
}
