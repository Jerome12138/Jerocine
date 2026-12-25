package com.jerocine.player;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import java.security.SecureRandom;
import java.security.cert.X509Certificate;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 弹幕数据助手（2026-12-25 M1）—— 拉取聚合弹幕 + 进程内池缓存，不碰任何 View。
 *
 * <p>链路：{@code GET {apiBase}/danmu/aggregate}（服务端按标题匹配 dandanplay v2，
 * 契约见 Harness docs/07-弹幕 调研文档）→ 解析毫秒时间轴 → 主线程回调挂载。
 * 口径对齐 web 端 useDanmaku：
 * <ul>
 *   <li><b>v1 整集拉取</b>（不搞分片懒加载）：多数整集几千条内存可承受，远离
 *       服务端限流（30 次/10s）；from/to 分段留待实测有压力再启用；</li>
 *   <li><b>池键去重</b>（{@link PlayerDanmuLogic#poolKey}）：同 epid 跨源不重拉，
 *       缓存命中直接回调；</li>
 *   <li><b>空语义</b>：200 + 空 comments / 解析失败 / 网络失败 → 回调空列表（= 无弹幕），
 *       不重试不打扰（服务端总开关关闭时也走这条路，端侧零特判）。</li>
 * </ul>
 *
 * <p>UA 复用 {@link PlayerActivity#MEDIA_UA}（与播放/探测同串）；TLS 与媒体链同款放宽
 * （老设备 CA 库旧, trust-all 镜像 {@code ApiClient.mediaOkhttp} 的传输策略）。
 */
public final class PlayerDanmuHelper {

    public static final String TAG = "PlayerDanmu";

    /** 单条弹幕（服务端毫秒时间轴原样保留，渲染层再映射 DFM 类型）。 */
    public static final class DanmuItem {
        public final long timeMs;
        public final String text;
        public final int color;
        public final int mode;

        public DanmuItem(long timeMs, String text, int color, int mode) {
            this.timeMs = timeMs;
            this.text = text;
            this.color = color;
            this.mode = mode;
        }
    }

    /** 弹幕就绪回调（主线程）。items 可能为空 = 无弹幕/拉取失败（调用方弱化按钮 + 点击提示）。 */
    public interface Callback {
        void onDanmu(String poolKey, List<DanmuItem> items);
    }

    /**
     * 进程内池上限（集）：换片/长追剧内存封顶，超出淘汰最旧。
     * 2026-12-25 由 8 降到 3 —— 1.9GB 设备上 Java 堆逼近上限（100MB 上限时实测 84~95MB 在用，
     * 切集后 GC 频繁）；每集弹幕列表是整集 DanmuItem（~1.7 万条字符串）约 2~3MB，8 集就是 20MB+。
     */
    private static final int CACHE_MAX = 3;

    private final PlayerSession session;
    private final String apiBase;
    private final String filmName;
    private final int year;
    private final String filmId;
    private final Callback callback;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final OkHttpClient client = buildClient();
    private final LinkedHashMap<String, List<DanmuItem>> cache = new LinkedHashMap<>();
    private String inFlightKey;
    /** 最新一次请求的池键(回调门槛): 切集后旧集在途响应只进池不回调, 防错集弹幕污染新集画面(2026-12-25 审查)。 */
    private String currentKey;

    public PlayerDanmuHelper(PlayerSession session, String apiBase, String filmName,
                             int year, String filmId, Callback callback) {
        this.session = session;
        this.apiBase = apiBase;
        this.filmName = filmName;
        this.year = year;
        this.filmId = filmId;
        this.callback = callback;
    }

    /** 按「当前集」请求弹幕：命中缓存立即回调；在途去重；缺上下文（本地/单 URL/无 apiBase）静默跳过。 */
    public void requestForCurrent() {
        int epIdx = session.player != null ? session.player.getCurrentMediaItemIndex() : -1;
        if (epIdx < 0 || session.localPlayback || session.isSingleLocalPlaylist()) {
            android.util.Log.i(TAG, "danmu skip: epIdx/local/single-local (epIdx=" + epIdx + ")");
            return;
        }
        if (apiBase == null || apiBase.trim().isEmpty()) {
            android.util.Log.i(TAG, "danmu skip: apiBase empty");
            return;
        }
        if (filmName == null || filmName.trim().isEmpty()) {
            android.util.Log.i(TAG, "danmu skip: filmName empty");
            return;
        }
        if (session.sourceList.isEmpty()
                || session.currentSourceIndex < 0
                || session.currentSourceIndex >= session.sourceList.size()) {
            android.util.Log.i(TAG, "danmu skip: sourceList unbound (n="
                    + session.sourceList.size() + ", idx=" + session.currentSourceIndex + ")");
            return;
        }
        android.util.Log.i(TAG, "danmu request: film=" + filmName + " ep=" + epIdx
                + " year=" + year + " apiBase=" + apiBase);

        PlayerSession.SourceData src = session.sourceList.get(session.currentSourceIndex);
        String epid = (src.epids != null && epIdx < src.epids.size()) ? src.epids.get(epIdx) : "";
        String epTitle = (src.titles != null && epIdx < src.titles.size()) ? src.titles.get(epIdx) : "";
        String key = PlayerDanmuLogic.poolKey(filmId, epid, session.currentSourceIndex, epIdx);
        if (key.equals(inFlightKey)) return;

        currentKey = key;
        List<DanmuItem> hit = cache.get(key);
        if (hit != null) {
            callback.onDanmu(key, hit);
            return;
        }

        inFlightKey = key;
        // 全量集名池只在「触发但无自带期号」时才收（桥接/锚点需要）—— 剧集裸「第N集」自带期号,
        // 主线程免收 24源×N集 的引用表(2026-12-25 复核); 收集仍在主线程做（源表刷新在主线程写,
        // 后台迭代会撞 CME）, 派生在后台线程算。
        com.jerocine.shell.epid.EpisodeKey curKey = com.jerocine.shell.epid.EpisodeKey.parse(epTitle);
        final String[] allTitles = (curKey.triggered() && curKey.num <= 0)
                ? collectAllTitles() : new String[0];
        final String keyFinal = key;
        exec.execute(() -> {
            PlayerDanmuLogic.Identity id = PlayerDanmuLogic.deriveIdentity(epTitle, allTitles);
            Map<String, String> query = PlayerDanmuLogic.query(filmName, epIdx, year, epid, epTitle, id.epNum, id.epk);
            List<DanmuItem> items = fetch(query);
            android.util.Log.i(TAG, "danmu fetched: n=" + (items == null ? -1 : items.size()) + " key=" + keyFinal);
            main.post(() -> {
                if (keyFinal.equals(inFlightKey)) inFlightKey = null;
                if (!items.isEmpty()) {
                    cache.put(keyFinal, items);
                    while (cache.size() > CACHE_MAX) {
                        String eldest = cache.keySet().iterator().next();
                        if (eldest.equals(keyFinal)) break;
                        cache.remove(eldest);
                    }
                }
                // 已切走: 只进池不回调(2026-12-25 审查) —— 切回该集时池命中自然复用,
                // 不拦会把旧集弹幕灌进新集画面(旧集响应晚到时还会覆盖新集结果)。
                if (!keyFinal.equals(currentKey)) {
                    android.util.Log.i(TAG, "danmu drop stale: key=" + keyFinal);
                    return;
                }
                // 空/失败也回调(2026-12-25): 调用方据此把按钮弱化 + 点击提示「无弹幕」
                callback.onDanmu(keyFinal, items);
            });
        });
    }

    /** Activity 销毁：停掉在途请求线程。 */
    public void shutdown() {
        exec.shutdownNow();
    }

    /** 全源集名串联（桥接/锚点池; web 同口径 detail.sources.flatMap(episodes)）。 */
    private String[] collectAllTitles() {
        ArrayList<String> all = new ArrayList<>();
        for (PlayerSession.SourceData sd : session.sourceList) {
            if (sd.titles != null) all.addAll(sd.titles);
        }
        return all.toArray(new String[0]);
    }

    // ============================ 拉取与解析（后台线程） ============================

    private List<DanmuItem> fetch(Map<String, String> query) {
        try {
            StringBuilder url = new StringBuilder(apiBase.trim().replaceAll("/+$", ""))
                    .append("/danmu/aggregate?");
            boolean first = true;
            for (Map.Entry<String, String> e : query.entrySet()) {
                if (!first) url.append('&');
                first = false;
                url.append(e.getKey()).append('=')
                        .append(java.net.URLEncoder.encode(e.getValue(), "UTF-8"));
            }
            Request req = new Request.Builder()
                    .url(url.toString())
                    .header("User-Agent", PlayerActivity.MEDIA_UA)
                    .get()
                    .build();
            try (Response resp = client.newCall(req).execute()) {
                if (!resp.isSuccessful() || resp.body() == null) return Collections.emptyList();
                return parse(resp.body().string());
            }
        } catch (Exception e) {
            Log.w(TAG, "danmu fetch failed", e);
            return Collections.emptyList();
        }
    }

    /** 响应形态：{@code {comments:[{time(ms), text, color, mode}], total}}。 */
    private static List<DanmuItem> parse(String json) {
        List<DanmuItem> out = new ArrayList<>();
        try {
            JsonElement root = JsonParser.parseString(json);
            JsonArray arr = root.getAsJsonObject().getAsJsonArray("comments");
            if (arr == null) return out;
            for (JsonElement el : arr) {
                JsonObject o = el.getAsJsonObject();
                double t = (o.has("time") && !o.get("time").isJsonNull())
                        ? o.get("time").getAsDouble() : -1d;
                String text = (o.has("text") && !o.get("text").isJsonNull())
                        ? o.get("text").getAsString() : null;
                if (text == null || text.trim().isEmpty() || t < 0) continue;
                int color = (o.has("color") && !o.get("color").isJsonNull())
                        ? o.get("color").getAsInt() : 0xFFFFFFFF;
                int mode = (o.has("mode") && !o.get("mode").isJsonNull())
                        ? o.get("mode").getAsInt() : 1;
                out.add(new DanmuItem((long) t, text.trim(), color, mode));
            }
        } catch (Exception e) {
            Log.w(TAG, "danmu parse failed", e);
        }
        return out;
    }

    /** 与播放/探测同款传输策略（trust-all + 放宽 hostname 校验）；弹幕是公开只读数据, 不走鉴权链。 */
    private static OkHttpClient buildClient() {
        try {
            TrustManager[] trustAll = new TrustManager[]{new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
                @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }};
            SSLContext ssl = SSLContext.getInstance("TLS");
            ssl.init(null, trustAll, new SecureRandom());
            return new OkHttpClient.Builder()
                    .sslSocketFactory(ssl.getSocketFactory(), (X509TrustManager) trustAll[0])
                    .hostnameVerifier((hostname, session1) -> true)
                    // 聚合接口冷路径要拉上游(6-10s+, 服务端自身超时 30s, 见 danmu_service.go):
                    // 2026-12-25 实测首次拉取 read 10s 必超时 ⇒ 全部影片「无弹幕」。对齐 30s。
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
                    .callTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false)
                    .build();
        } catch (Exception e) {
            return new OkHttpClient.Builder()
                    .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .callTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false)
                    .build();
        }
    }
}
