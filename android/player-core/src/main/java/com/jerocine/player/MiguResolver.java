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
 * <p>其中的 {@code f=} 已是历史字段：上游现在只回 m3u8，端侧一律按 HLS 播，解析时不再看它
 *
 * <p>为什么在端上签（方案 §5.1）：服务器在新加坡，playurl 实测 403
 * {@code COPYRIGHT_AREA_INVALID}，是地域限制而非签名问题；服务端转发直播是明确不做项。
 *
 * <p>设计要点：
 * <ul>
 *   <li>**集中一处**：由 {@code ResolvingDataSource} 在 loader 线程调用，切台/重试/换源
 *       全部自动覆盖，UI 与 PlayerSession 零改动；</li>
 *   <li>**会话内缓存**：同一 pid 60s 内复用，避免每次 DataSpec 都签一遍
 *       （HLS 的分片地址已是真实地址，不会再进这里）；</li>
 *   <li>**必须跟随 302**：playurl 给的地址会跳到另一台 CDN（同路径不同主机），而 HLS 清单里的
 *       子清单是**相对地址**——按跳转前的主机去解析会 661。所以解析结果必须是跳转后的最终地址
 *       （见 {@link RedirectResolver}）；</li>
 *   <li>**失败可分类**：版权受限 / 签名失效 / 网络，上层据此决定「提示不可用」还是「重试」。</li>
 * </ul>
 *
 * <p>2026-12-04 起上游现状：playurl 只回 m3u8（不再有 FLV），且取流必须带
 * {@code AppVersion/TerminalId/X-UP-CLIENT-CHANNEL-ID} 三个 android 头（720P 还要
 * {@code ClientId}），否则 v1 接口回 {@code 401 节目异常} 或只给 540P。
 * <p><b>不要带 {@code appCode}</b>（2026-12-17 定位）：2026-12-15 的
 * {@code 401 BLACK_APP_OR_TERMINAL} 根因是请求头带了 {@code appCode=miguvideo_default_android}；
 * 去掉该头后旧的 2600034600 签名/720P 链路原样恢复，不需要换签名算法或版本号。
 */
public final class MiguResolver {

    /** 解析结果缓存时长：短于常见签名有效期，又足以覆盖一次播放会话的重复取流。 */
    static final long CACHE_TTL_MS = 60_000L;

    /**
     * 咪咕 token（播放地址）有效期基准，**2 小时**（2026-12-05 用户拍板；沿革 30 分钟 → 1 小时 → 2 小时）。
     *
     * <p>依据（2026-12-05 有界探测定论）：两条独立签发的地址各自持续轮询，**均在 +170min
     * 仍返回 200、+180min 首次返回 660**（660 = 已过期，与 661 鉴权失败不同码）。两个样本
     * 落在同一个 10 分钟窗口、且跨越午夜，故真实寿命约 {@code (170min, 180min]}，即约 3 小时。
     *
     * <p>取值 2 小时仍**稳稳短于实测下界 170 分钟**，这是本常量最重要的约束：TTL 一旦超过
     * 真实寿命，预刷新链就会在地址已失效后才触发，用户必然先看到一次失败。所以宁可留大
     * 余量，不贴着 170/180 走。
     *
     * <p>预刷新点仍是 {@link #PREFETCH_RATIO} = 70%，即 84 分钟；距实测失效率（170~180 分钟）
     * 还有 86~96 分钟余量，换算过来足够覆盖「预刷新本身失败一次 + 惰性重签」这条兜底路径。
     * 该比例本轮刻意**未改动**：改 TTL 与改比例是两个独立决定，混在一起会让回归定位变难。
     *
     * <p>若后续再观测到真实寿命变化，调大 TTL 前请先确认
     * {@link #MIN_PREFETCH_DELAY_MS} 仍然小于 {@code TOKEN_TTL_MS * PREFETCH_RATIO}。
     */
    static final long TOKEN_TTL_MS = 120 * 60_000L;

    /** 预刷新触发点：TTL 的 70%（留出重试与网络抖动余量）。 */
    static final double PREFETCH_RATIO = 0.7;

    /** 预刷新最小间隔：防止「刚刷过又排一次」把上游打成脉冲。 */
    static final long MIN_PREFETCH_DELAY_MS = 60_000L;

    /** 到期前预刷新用的调度器（可注入，测试用假实现）。 */
    interface Refresher {
        void schedule(Runnable task, long delayMs);
    }

    /** 预刷新成功后的回调（宿主据此决定要不要换到新地址继续播）。 */
    public interface TokenListener {
        void onTokenRefreshed(String pid);
    }

    private static final Refresher DEFAULT_REFRESHER = (task, delayMs) -> {
        java.util.concurrent.ScheduledExecutorService svc =
                java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "migu-token-refresh");
                    t.setDaemon(true);
                    return t;
                });
        svc.schedule(task, delayMs, java.util.concurrent.TimeUnit.MILLISECONDS);
    };

    private Refresher refresher = DEFAULT_REFRESHER;
    private TokenListener tokenListener;
    /** 已排期待刷新的 pid（避免重复解析时堆出一串定时任务）。 */
    // 2026-12-05: newKeySet 是 API 24+；minSdk 21 无 desugaring 会在 Android 6 上
    // NoClassDefFoundError。改用 Collections.newSetFromMap（API 1）保持同一语义。
    private final java.util.Set<String> prefetchScheduled =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    /** 取流失败分类。 */
    public enum FailureKind {
        /** 频道级版权/地域限制：重试无意义，应显示「该频道暂不可用」 */
        RESTRICTED,
        /**
         * 上游要求升级客户端版本（2026-12-15 实测：code=413 /
         * rid=WUDALIANSAI_FUFEI_VERSION_UPGRADE / 「当前版本不支持播放该内容，请升级最新版本」）。
         *
         * 重试、重签、换画质都**不会**成功 —— 本端模拟的客户端版本已被上游判旧。
         * 必须单独分类，否则会被当成 {@link #SIGN_INVALID} 反复重签，
         * 用户看到的就是「一直转圈，几十秒后报 2000」。
         */
        UPGRADE_REQUIRED,
        /** 签名/参数失效（661、空地址）：可重签一次 */
        SIGN_INVALID,
        /** 网络错误：可退避重试 */
        NETWORK,
        /**
         * 服务端算法结构版本超出客户端可解析范围（方案 C 形态 1 版本门控）：
         * 必须升级 App 才能用，重签/换画质都无效。
         */
        APP_UPGRADE_REQUIRED,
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

    /**
     * 跟随 302 取最终地址（可注入）。
     *
     * <p>为什么必须做：playurl 给的主清单会 302 到另一台 CDN（路径不变、主机/端口变），
     * 而主清单里的子清单（{@code 01.m3u8?...}）是**相对地址**。若把跳转前的地址交给播放器，
     * 播放器会把相对地址解析到跳转前的主机上，那个节点不认这串 {@code encrypt} 参数 → 661。
     */
    public interface RedirectResolver {
        /** @return 跟随重定向后的最终地址 */
        String effectiveUrl(String url) throws IOException;
    }

    /**
     * 解析出的虚拟地址组成。
     *
     * <p>只有 pid：虚拟地址里的 {@code f=flv|hls} 是历史字段（上游现在只出 m3u8），
     * 不再影响取流，保留解析兼容即可。
     */
    static final class Parsed {
        final String pid;

        Parsed(String pid) {
            this.pid = pid;
        }

        String cacheKey() {
            return pid;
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
    /** 可为 null（单测只验签名/扰码，不发真实请求）。 */
    private final RedirectResolver redirects;
    /**
     * 解析结果缓存。**必须并发安全**：ResolvingDataSource 在 loader 线程调用，
     * 而 HLS/多轨场景下可能有不止一个 loader 线程；普通 HashMap 并发写会丢条目甚至死循环。
     */
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    public MiguResolver(Fetcher fetcher) {
        this(fetcher, new OrgJsonParser(), null);
    }

    public MiguResolver(Fetcher fetcher, ResponseParser parser) {
        this(fetcher, parser, null);
    }

    public MiguResolver(Fetcher fetcher, ResponseParser parser, @Nullable RedirectResolver redirects) {
        this.fetcher = fetcher;
        this.parser = parser;
        this.redirects = redirects;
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
        long now = System.currentTimeMillis();
        Entry cached = cache.get(p.cacheKey());
        if (cached != null && now - cached.atMs < CACHE_TTL_MS) {
            // 命中缓存也要补排预刷新：预刷新 → 宿主静默换址 → 再次 resolve 命中缓存，
            // 靠这里把「下一次预刷新」接上，形成只在真正被使用的频道上延续的续期链。
            schedulePrefetch(p, now - cached.atMs);
            return cached.url;
        }
        try {
            String url = doResolve(p, now);
            cache.put(p.cacheKey(), new Entry(url, now));
            schedulePrefetch(p, 0L);
            return url;
        } catch (ResolveException e) {
            if (e.kind != FailureKind.SIGN_INVALID) throw e;
            // 661/空地址多因时钟偏差或上游算法微调：用新时间戳重签一次
            String url = doResolve(p, System.currentTimeMillis());
            cache.put(p.cacheKey(), new Entry(url, System.currentTimeMillis()));
            schedulePrefetch(p, 0L);
            return url;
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

    /** 注入预刷新调度器（测试用；生产用默认单线程守护调度）。 */
    void setRefresher(@Nullable Refresher r) {
        this.refresher = r != null ? r : DEFAULT_REFRESHER;
    }

    /** 注册预刷新回调（LivePlayerActivity 用它做「不打断」的静默换址）。 */
    public void setTokenListener(@Nullable TokenListener l) {
        this.tokenListener = l;
    }

    /** 清缓存（切源/退出时可选调用）。 */
    public void clear() {
        cache.clear();
    }

    /**
     * 到期前在后台重签一次，把新地址塞回缓存并通知宿主。
     *
     * <p>为什么要预刷新（2026-12-04 用户要求）：token 有有效期，等它失效再重签会让用户
     * 先看到一次失败/黑屏再恢复。提前重签后，前台那次失效直接命中新地址 —— 失败路径仍在
     * （兜底），但正常情况下走不到。
     *
     * <p>失败静默：预刷新失败不影响当前播放，下一次真正需要时会走 {@link #resolve} 的
     * 惰性重签（含 661 的一次性重试）。
     */
    private void schedulePrefetch(Parsed p, long ageMs) {
        if (refresher == null || !prefetchScheduled.add(p.cacheKey())) return;
        long delay = (long) (TOKEN_TTL_MS * PREFETCH_RATIO) - Math.max(0L, ageMs);
        if (delay < MIN_PREFETCH_DELAY_MS) delay = MIN_PREFETCH_DELAY_MS;
        refresher.schedule(() -> {
            prefetchScheduled.remove(p.cacheKey());
            try {
                long now = System.currentTimeMillis();
                String url = doResolve(p, now);
                cache.put(p.cacheKey(), new Entry(url, now));
                TokenListener l = tokenListener;
                if (l != null) l.onTokenRefreshed(p.pid);
            } catch (IOException ignore) {
                // 预刷新失败：留给惰性路径，别打扰正在播的画面
            }
        }, delay);
    }

    private String doResolve(Parsed p, long timestampMs) throws IOException {
        // 720P 优先，拿不到再退 540P：上游对部分频道/时段会把 720P 压成空地址或 409，
        // 但 540P 基本always 有。版权受限（RESTRICTED）不降画质重试 —— 降了也一样。
        String raw = "";
        ResolveException last = null;
        for (int rate : new int[] {RATE_HD, RATE_SD}) {
            try {
                raw = fetchStreamUrl(p.pid, rate, timestampMs);
                if (raw != null && !raw.isEmpty()) break;
            } catch (ResolveException e) {
                // 版权限制 / 版本过旧：换画质同样不成立，立即上抛，别把三档画质都试一遍
                if (e.kind == FailureKind.RESTRICTED || e.kind == FailureKind.UPGRADE_REQUIRED
                        || e.kind == FailureKind.APP_UPGRADE_REQUIRED) throw e;
                last = e;
            }
        }
        if (raw == null || raw.isEmpty()) {
            if (last != null) throw last;
            throw new ResolveException(FailureKind.SIGN_INVALID, "咪咕 playurl 未返回播放地址");
        }
        // ddCalcu 扰码 + 端侧参数（缺任一步 CDN 都会拒）
        String signed = MiguScrambler.appendAndroidTail(MiguScrambler.scramble(raw));
        if (redirects == null) return signed;
        // 主清单会 302 到另一台 CDN；子清单是相对地址，必须给播放器**跳转后**的地址
        try {
            return redirects.effectiveUrl(signed);
        } catch (IOException e) {
            throw new ResolveException(FailureKind.NETWORK, "咪咕播放列表取流失败", e);
        }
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
            // f=flv|hls 是历史字段，上游现在只出 m3u8，解析时不再区分
            return new Parsed(pid);
        } catch (java.net.URISyntaxException e) {
            throw new ResolveException(FailureKind.UNKNOWN, "咪咕地址解析失败: " + uri, e);
        }
    }

    /**
     * 拼 playurl 请求地址。
     *
     * <p>恒要 HLS：{@code JcMediaSourceFactory} 对 {@code migu://} 一律用 HLS 工厂，
     * 所以要来的东西必须是 m3u8 —— {@code flvEnable} 的取值不能随手改（见下方注释）。
     */
    static String buildPlayurl(String pid, String salt, int rateType, long timestampMs) {
        String sign = MiguSigner.sign(timestampMs, pid, salt);
        return buildPlayurl(pid, salt, rateType, timestampMs, sign);
    }

    /** 带外部签名的 playurl 拼装（供测试/参考；生产走 4 参版本地签名）。 */
    static String buildPlayurl(String pid, String salt, int rateType, long timestampMs, String sign) {
        return "https://play.miguvideo.com/playurl/v1/play/playurl"
                + "?sign=" + sign
                + "&rateType=" + rateType
                + "&contId=" + MiguScrambler.encode(pid)
                + "&timestamp=" + timestampMs
                + "&salt=" + salt
                // flvEnable 必须 false：我们只播 HLS（JcMediaSourceFactory 对 migu:// 恒用 HLS 工厂）。
                // 上游绝大多数频道会忽略这个参数照回 m3u8，但 CCTV5 / CCTV5+ 这两个
                // （cctv5hdnew / cctv5plusnew 路径）会**真的回 FLV 流本体**（实测 5~6MB 二进制），
                // 交给 HLS 解析器必然失败 —— 表现为这两个频道一直报错，其余频道正常
                // （2026-12-04 真机 + 实测定论）。
                + "&flvEnable=false"
                + "&super4k=true"
                + "&4kvivid=true&2Kvivid=true&vivid=2";
    }

    /** 取一次 playurl，返回（已签名的）播放地址；空串表示该画质没有可用地址。 */
    private String fetchStreamUrl(String pid, int rateType, long timestampMs) throws IOException {
        // 方案 C：本地签名（常量由服务器下发到 MiguSigner）。纯计算、零网络，无每频道签名请求。
        String salt = MiguSigner.newSalt();
        String sign;
        try {
            sign = MiguSigner.sign(timestampMs, pid, salt);
        } catch (MiguSigner.NeedUpgradeException e) {
            // 算法结构版本超限：明确报错提示升级 App，不拿旧模板硬算
            throw new ResolveException(FailureKind.APP_UPGRADE_REQUIRED, "咪咕签名需升级 App 才可用", e);
        }
        String playUrl = buildPlayurl(pid, salt, rateType, timestampMs, sign);
        String json;
        try {
            json = fetcher.get(playUrl);
        } catch (IOException e) {
            throw new ResolveException(FailureKind.NETWORK, "咪咕 playurl 请求失败", e);
        }
        return parser.parseUrl(json);
    }

    /** 首选画质：旧版客户端的 720P。 */
    static final int RATE_HD = 3;
    /** 回落画质：540P。1080P（4）要会员，一律 409，不做。 */
    static final int RATE_SD = 2;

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

    /**
     * playurl 响应的失败分类（**纯函数**，不依赖 org.json）。
     *
     * <p>抽出来的原因：JVM 单测里 `org.json` 是 android.jar 的空壳（调用即抛），
     * 分类逻辑留在解析器里就没法测 —— 而这里恰恰是最要紧的一层判断。
     *
     * @param code  响应 code 字段（字符串形态，兼容 "413" 与 413）
     * @param rid   响应 rid 字段（如 WUDALIANSAI_FUFEI_VERSION_UPGRADE）
     * @param msg   message 字段
     * @param is403 code 数值为 403（版权/地域）
     * @return 失败分类；null 表示不是失败（继续取播放地址）
     */
    static FailureKind classifyFailure(String code, String rid, String msg, boolean is403) {
        // 版权/地域限制：按频道屏蔽，不是源故障
        if (msg.contains("COPYRIGHT_AREA_INVALID") || msg.contains("COPYRIGHT_SHIELD_INVALID")
                || is403) {
            return FailureKind.RESTRICTED;
        }
        // 版本过旧（2026-12-15 线上实测）：code=413 + rid=..._VERSION_UPGRADE，
        // 文案「当前版本不支持播放该内容，请升级最新版本」。重试/换画质都不会成功。
        if ("413".equals(code) || (rid != null && rid.contains("VERSION_UPGRADE"))
                || (msg != null && msg.contains("升级"))) {
            return FailureKind.UPGRADE_REQUIRED;
        }
        // **客户端被上游拉黑（2026-12-15 真机 + 本机 curl 双重复现）**：
        // code=401 + rid=BLACK_APP_OR_TERMINAL（playCode 401001007），
        // 文案「为了保障您的个人信息安全和更好的用户体验，请更新至最新版本」。
        //
        // 这一条原本落到 `return null`（"不是失败"）→ 解析器拿不到地址 → 抛出
        // 普通 IOException → ExoPlayer 归为 ERROR_CODE_IO_UNSPECIFIED(2000)。
        // 用户看到的就是「一直 loading，然后一个裸错误码 2000」，完全不知道发生了什么。
        //
        // 【2026-12-17 备注 · 根因已定位】触发条件是请求头带了
        // `appCode: miguvideo_default_android`（旧版 AppVersion 2600034600 带上即中）。
        // 去掉该头后 2600034600 + 旧签名 + 720P 链路恢复 200（实测 m3u8/分片全通），
        // 已从请求构造里移除 appCode；本分类保留，兜底将来上游再变。以下旧观察是带
        // appCode 时的结果：
        // - 版本 2600034600 恒返回 BLACK_APP_OR_TERMINAL，与渠道 ID、额外参数无关；
        // - 版本 2600034000~2600034900 / 2600037000 返回 401 CHECK_ENCRY_NOT_MATCH。
        // ⇒ 命中即拒；换画质/重试/换参数都不会成功。
        if (rid != null && rid.contains("BLACK_APP_OR_TERMINAL")) {
            return FailureKind.UPGRADE_REQUIRED;
        }
        if (msg != null && msg.contains("更新至最新版本")) {
            return FailureKind.UPGRADE_REQUIRED;
        }
        // 签名失效：可重签一次
        if ("661".equals(code) || (msg != null && msg.contains("661"))) {
            return FailureKind.SIGN_INVALID;
        }
        return null;
    }

    /** 生产用解析器：org.json（与播放层其余 JSON 处理同口径）。 */
    static final class OrgJsonParser implements ResponseParser {
        @Override
        public String parseUrl(String json) throws ResolveException {
            try {
                JSONObject root = new JSONObject(json == null ? "" : json);
                String msg = root.optString("message", "");
                String code = root.optString("code", "");
                String rid = root.optString("rid", "");
                FailureKind kind = classifyFailure(code, rid, msg, root.optInt("code", 0) == 403);
                if (kind != null) {
                    throw new ResolveException(kind, "咪咕拒绝: code=" + code + " rid=" + rid
                            + " msg=" + msg);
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
