package com.jerocine.player;

import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.io.IOException;
import java.net.URI;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 咪咕虚拟地址 {@code migu://<pid>?f=flv|hls} → 真实可播地址（端侧现签）。
 *
 * <p>为什么在端上签（方案 §5.1）：服务器在新加坡，playurl 实测 403
 * {@code COPYRIGHT_AREA_INVALID}，是地域限制而非签名问题；服务端转发直播是明确不做项。
 *
 * <p>设计要点：
 * <ul>
 *   <li>**集中一处**：由 {@code ResolvingDataSource} 在 loader 线程调用，切台/重试/换源
 *       全部自动覆盖，UI 与 PlayerSession 零改动；</li>
 *   <li>**会话内缓存**：同一 (pid, 封装) 60s 内复用，避免每次 DataSpec 都签一遍
 *       （HLS 的分片地址已是真实地址，不会再进这里）；</li>
 *   <li>**失败可分类**：版权受限 / 签名失效 / 网络，上层据此决定「提示不可用」还是「重试」。</li>
 * </ul>
 */
public final class MiguResolver {

    /** 解析结果缓存时长：短于常见签名有效期，又足以覆盖一次播放会话的重复取流。 */
    static final long CACHE_TTL_MS = 60_000L;

    /** 取流失败分类。 */
    public enum FailureKind {
        /** 频道级版权/地域限制：重试无意义，应显示「该频道暂不可用」 */
        RESTRICTED,
        /** 签名/参数失效（661、空地址）：可重签一次 */
        SIGN_INVALID,
        /** 网络错误：可退避重试 */
        NETWORK,
        /** 其它（上游结构变化等） */
        UNKNOWN
    }

    /** 解析异常（带分类）。 */
    public static final class ResolveException extends IOException {
        public final FailureKind kind;

        public ResolveException(FailureKind kind, String message) {
            super(message);
            this.kind = kind;
        }

        public ResolveException(FailureKind kind, String message, Throwable cause) {
            super(message, cause);
            this.kind = kind;
        }
    }

    /** HTTP 取文本（可注入，便于测试）。 */
    public interface Fetcher {
        String get(String url) throws IOException;
    }

    /** playurl 响应解析（抽成接口：主实现用 org.json，测试注入替身）。 */
    public interface ResponseParser {
        /** @return 上游给的播放地址；空串表示没有可用地址 */
        String parseUrl(String json) throws ResolveException;
    }

    /** 解析出的虚拟地址组成。 */
    static final class Parsed {
        final String pid;
        final boolean flv;

        Parsed(String pid, boolean flv) {
            this.pid = pid;
            this.flv = flv;
        }

        String cacheKey() {
            return pid + "|" + (flv ? "flv" : "hls");
        }
    }

    private static final class Entry {
        final String url;
        final long atMs;

        Entry(String url, long atMs) {
            this.url = url;
            this.atMs = atMs;
        }
    }

    private final Fetcher fetcher;
    private final ResponseParser parser;
    /**
     * 解析结果缓存。**必须并发安全**：ResolvingDataSource 在 loader 线程调用，
     * 而 HLS/多轨场景下可能有不止一个 loader 线程；普通 HashMap 并发写会丢条目甚至死循环。
     */
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    /**
     * 已判定「FLV 播不了、改用 HLS」的 pid（方案 §5.4 的回落）。
     * 回落是**同源换封装**，不是换源：不计入源健康度、不触发换源 UI。
     */
    private final java.util.Set<String> forcedHls = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public MiguResolver(Fetcher fetcher) {
        this(fetcher, new OrgJsonParser());
    }

    public MiguResolver(Fetcher fetcher, ResponseParser parser) {
        this.fetcher = fetcher;
        this.parser = parser;
    }

    /** 是否咪咕虚拟地址。 */
    public static boolean isMiguUri(@Nullable String uri) {
        return uri != null && uri.regionMatches(true, 0, "migu:", 0, 5);
    }

    /**
     * 解析为真实地址。
     *
     * @throws ResolveException 带 {@link FailureKind}，调用方据此决定提示/重试
     */
    public String resolve(String miguUri) throws IOException {
        Parsed p = parseMiguUri(miguUri);
        if (p.flv && forcedHls.contains(p.pid)) {
            // 该频道已被判定 FLV 不可用 → 用 HLS 重新签名（缓存键含封装，不会撞上旧的 FLV 条目）
            p = new Parsed(p.pid, false);
        }
        long now = System.currentTimeMillis();
        Entry cached = cache.get(p.cacheKey());
        if (cached != null && now - cached.atMs < CACHE_TTL_MS) {
            return cached.url;
        }
        try {
            String url = doResolve(p, now);
            cache.put(p.cacheKey(), new Entry(url, now));
            return url;
        } catch (ResolveException e) {
            if (e.kind != FailureKind.SIGN_INVALID) throw e;
            // 661/空地址多因时钟偏差或上游算法微调：用新时间戳重签一次
            String url = doResolve(p, System.currentTimeMillis());
            cache.put(p.cacheKey(), new Entry(url, System.currentTimeMillis()));
            return url;
        }
    }

    /**
     * 标记「该频道改用 HLS」。由播放侧在 FLV 起播失败时调用一次（幂等）。
     * 只影响后续 resolve，不动已经缓存好的 FLV 地址（键不同）。
     */
    public void forceHls(@Nullable String pid) {
        if (pid != null && !pid.isEmpty()) {
            forcedHls.add(pid);
            cache.remove(pid + "|hls"); // 让下一次重新签，避免用到过期地址
        }
    }

    /** 该 pid 是否已被判定「改用 HLS」。工厂据此选媒体源类型（虚拟地址里的 f 已不代表真实封装）。 */
    public boolean isForcedHls(@Nullable String pid) {
        return pid != null && !pid.isEmpty() && forcedHls.contains(pid);
    }

    /** 该地址是否请求 FLV 封装（migu://...?f=flv 或缺省）。 */
    public static boolean isFlvRequest(@Nullable String uri) {
        if (!isMiguUri(uri)) return false;
        try {
            return parseMiguUri(uri).flv;
        } catch (ResolveException e) {
            return false;
        }
    }

    /** 取 pid（解析失败返回空串）。 */
    public static String pidOf(@Nullable String uri) {
        if (!isMiguUri(uri)) return "";
        try {
            return parseMiguUri(uri).pid;
        } catch (ResolveException e) {
            return "";
        }
    }

    /** 清缓存（切源/退出时可选调用）。 */
    public void clear() {
        cache.clear();
    }

    private String doResolve(Parsed p, long timestampMs) throws IOException {
        String playUrl = buildPlayurl(p.pid, p.flv, timestampMs);
        String json;
        try {
            json = fetcher.get(playUrl);
        } catch (IOException e) {
            throw new ResolveException(FailureKind.NETWORK, "咪咕 playurl 请求失败", e);
        }
        String raw = parser.parseUrl(json);
        if (raw == null || raw.isEmpty()) {
            throw new ResolveException(FailureKind.SIGN_INVALID, "咪咕 playurl 未返回播放地址");
        }
        // ddCalcu 扰码 + 端侧参数（缺任一步 CDN 都会拒）
        return MiguScrambler.appendAndroidTail(MiguScrambler.scramble(raw));
    }

    // ---- 纯函数部分（JVM 可测） ----

    /** 解析 migu:// URI。scheme 之外的部分按 host/authority 取 pid。 */
    static Parsed parseMiguUri(String uri) throws ResolveException {
        if (uri == null || !isMiguUri(uri)) {
            throw new ResolveException(FailureKind.UNKNOWN, "不是咪咕地址: " + uri);
        }
        try {
            URI u = new URI(uri.trim());
            String pid = u.getAuthority();
            if (pid == null || pid.isEmpty()) {
                pid = u.getPath(); // 兜底：migu:///123 这类
            }
            pid = pid == null ? "" : pid.replace("/", "").trim();
            if (pid.isEmpty()) {
                throw new ResolveException(FailureKind.UNKNOWN, "咪咕地址缺少 pid: " + uri);
            }
            String fmt = queryParam(u.getRawQuery(), "f");
            return new Parsed(pid, !"hls".equalsIgnoreCase(fmt));
        } catch (java.net.URISyntaxException e) {
            throw new ResolveException(FailureKind.UNKNOWN, "咪咕地址解析失败: " + uri, e);
        }
    }

    /**
     * 拼 playurl 请求地址。
     *
     * <p>注意 {@code flvEnable} 与 {@code f} 必须一致：想拿 HLS 却传 true，上游会继续给 FLV，
     * 回落链路就形同虚设。
     */
    static String buildPlayurl(String pid, boolean flv, long timestampMs) {
        String sign = MiguSigner.sign(timestampMs, pid);
        return "https://play.miguvideo.com/playurl/v1/play/playurl"
                + "?sign=" + sign
                + "&contId=" + MiguScrambler.encode(pid)
                + "&timestamp=" + timestampMs
                + "&salt=1230024"
                + "&rateType=2"
                + "&flvEnable=" + flv
                + "&super4k=true";
    }

    /** 取查询参数（不解码，够用）。 */
    static String queryParam(String rawQuery, String name) {
        if (rawQuery == null || rawQuery.isEmpty()) return "";
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            if (pair.substring(0, eq).equalsIgnoreCase(name)) {
                return pair.substring(eq + 1);
            }
        }
        return "";
    }

    /** 生产用解析器：org.json（与播放层其余 JSON 处理同口径）。 */
    static final class OrgJsonParser implements ResponseParser {
        @Override
        public String parseUrl(String json) throws ResolveException {
            try {
                JSONObject root = new JSONObject(json == null ? "" : json);
                String msg = root.optString("message", "");
                // 版权/地域限制：按频道屏蔽，不是源故障
                if (msg.contains("COPYRIGHT_AREA_INVALID") || msg.contains("COPYRIGHT_SHIELD_INVALID")
                        || root.optInt("code", 0) == 403) {
                    throw new ResolveException(FailureKind.RESTRICTED, "咪咕版权限制: " + msg);
                }
                String code = root.optString("code", "");
                if ("661".equals(code) || msg.contains("661")) {
                    throw new ResolveException(FailureKind.SIGN_INVALID, "咪咕签名失效(661)");
                }
                JSONObject body = root.optJSONObject("body");
                if (body == null) return "";
                JSONObject info = body.optJSONObject("urlInfo");
                if (info == null) return "";
                // 上游字段名在不同版本里出现过 url / playUrl 两种，都兜住
                String url = info.optString("url", "");
                if (url.isEmpty()) url = info.optString("playUrl", "");
                return url;
            } catch (ResolveException e) {
                throw e;
            } catch (Exception e) {
                throw new ResolveException(FailureKind.UNKNOWN, "咪咕 playurl 响应解析失败", e);
            }
        }
    }
}
