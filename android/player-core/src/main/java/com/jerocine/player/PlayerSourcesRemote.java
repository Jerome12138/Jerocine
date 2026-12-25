package com.jerocine.player;

import android.os.Handler;
import android.os.Looper;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 全量片源（sources）动态自取 —— 「启动只传当前源」的配套（2026-12-18）。
 *
 * <p>背景：壳层启播把全量源（如 24 源 × 2146 集 ≈ 627KB）编码成 sources_json 塞 Intent
 * extras，撞 Binder 事务上限 → TransactionTooLargeException → 每次播放闪退（投影仪实测）。
 * 现改为：启动载荷只带当前源（几十 KB），其余源由播放器自己向服务器拉
 * {@code GET /films/{mid}/play}：
 * <ul>
 *   <li>启动（载荷只有当前源时）后台拉一次；</li>
 *   <li>打开「切源」弹窗时再刷新（PlayerSession.sourcesRefreshRequester → 本类 fetchAsync）。</li>
 * </ul>
 *
 * <p>**不落文件、只做进程内内存缓存**（2026-12-18 用户定）：数据本来就是动态拉的服务端，
 * 文件缓存要维护文件读写/陈旧数据/换片清理等一堆边界，不值得；而「退出播放器再进同一片」
 * （Activity 重建、进程未死）这种场景确实需要即时补全 → 直接放进程内存（单槽，只留最近一片）。
 * 进程一死/换片即失效，正好「只在播放时才有用」的语义。
 *
 * <p>解析口径与壳层 {@code buildNativePlayerPayload} 一致：url 空的集跳过；
 * title = 「片名 · 集名」；epid 透传。
 */
public final class PlayerSourcesRemote {

    public interface Callback {
        /** @param sources 拉到的全量源；失败/无数据 = null（调用方保持旧列表） */
        void onDone(ArrayList<PlayerSession.SourceData> sources);
    }

    /** 进程内存缓存：filmId → 全量源（单槽，只留最近一片；不落文件）。 */
    private static String memFilmId;
    private static ArrayList<PlayerSession.SourceData> memSources;

    private PlayerSourcesRemote() {}

    /** 记住某片的全量源（进程内存，单槽）。 */
    static synchronized void remember(String filmId, ArrayList<PlayerSession.SourceData> sources) {
        if (filmId == null || filmId.isEmpty() || sources == null || sources.isEmpty()) return;
        memFilmId = filmId;
        memSources = sources;
    }

    /**
     * 取某片的进程内存缓存；没有 → null。
     * 返回**新的外层列表**（元素 SourceData 对象共享 —— 它们解析后不再被修改，免挨腿拷）。
     */
    static synchronized ArrayList<PlayerSession.SourceData> recall(String filmId) {
        if (filmId == null || filmId.isEmpty() || memSources == null) return null;
        if (!filmId.equals(memFilmId)) return null;
        return new ArrayList<>(memSources);
    }

    /** 清空进程内存缓存（测试隔离 / 换片清干净用）。 */
    static synchronized void clearMemoryCache() {
        memFilmId = null;
        memSources = null;
    }

    /**
     * 解析 {@code GET /films/{mid}/play} 的响应（detail.name + detail.sources[].episodes[]）。
     * 口径与壳层 buildNativePlayerPayload 一致：url 空的集跳过；title = 「片名 · 集名」。
     *
     * <p>用 gson 而非 org.json：单测环境把 org.json 当 stub（调了就抛 not mocked）⇒ 解析不可测。
     */
    static ArrayList<PlayerSession.SourceData> parsePlayResponse(String json) {
        ArrayList<PlayerSession.SourceData> out = new ArrayList<>();
        if (json == null || json.isEmpty()) return out;
        try {
            JsonElement rootEl = JsonParser.parseString(json);
            if (rootEl == null || !rootEl.isJsonObject()) return out;
            JsonElement detailEl = rootEl.getAsJsonObject().get("detail");
            if (detailEl == null || !detailEl.isJsonObject()) return out;
            JsonObject detail = detailEl.getAsJsonObject();
            String filmName = asStr(detail, "name");
            JsonElement arrEl = detail.get("sources");
            if (arrEl == null || !arrEl.isJsonArray()) return out;
            JsonArray arr = arrEl.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                JsonElement srcEl = arr.get(i);
                if (srcEl == null || !srcEl.isJsonObject()) continue;
                JsonObject src = srcEl.getAsJsonObject();
                PlayerSession.SourceData sd = new PlayerSession.SourceData();
                sd.id = asStr(src, "id");
                String nm = asStr(src, "name");
                sd.name = nm.isEmpty() ? ("源 " + (i + 1)) : nm;
                sd.tier = asStr(src, "tier"); // 质量档位（2026-12-25，未评 = ""）
                sd.resolution = asStr(src, "resolution"); // 主分辨率（2026-12-25，空 = 未知）
                JsonElement epsEl = src.get("episodes");
                if (epsEl != null && epsEl.isJsonArray()) {
                    JsonArray eps = epsEl.getAsJsonArray();
                    for (int j = 0; j < eps.size(); j++) {
                        JsonElement epEl = eps.get(j);
                        if (epEl == null || !epEl.isJsonObject()) continue;
                        JsonObject ep = epEl.getAsJsonObject();
                        String link = asStr(ep, "link");
                        if (link.isEmpty()) continue;
                        String epName = asStr(ep, "episode");
                        sd.urls.add(link);
                        sd.titles.add((filmName + " · " + epName).trim());
                        sd.rawTitles.add(epName);
                        sd.epids.add(asStr(ep, "epid"));
                    }
                }
                if (!sd.urls.isEmpty()) out.add(sd);
            }
        } catch (Exception e) {
            return new ArrayList<>();
        }
        return out;
    }

    /** 取字符串字段；缺/null/非字符串 → 空串。 */
    private static String asStr(JsonObject o, String key) {
        JsonElement el = o.get(key);
        if (el == null || el.isJsonNull()) return "";
        try {
            return el.getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    /** 按源 id 找下标；找不到 -1。 */
    static int indexOfId(List<PlayerSession.SourceData> list, String id) {
        if (list == null || id == null) return -1;
        for (int i = 0; i < list.size(); i++) {
            if (id.equals(list.get(i).id)) return i;
        }
        return -1;
    }

    /**
     * 把 fresh（全量源）原地合并进 currentList（session.sourceList）：
     * 当前源的 SourceData 对象保持原样（正在播的那份），其余源用 fresh 的。
     *
     * @return 合并后的当前源下标；不能合并时 -1（列表不动 —— 宁可不换，不乱换）。
     */
    static int mergeInPlace(ArrayList<PlayerSession.SourceData> currentList, int curIndex,
                            List<PlayerSession.SourceData> fresh) {
        if (currentList == null || currentList.isEmpty()) return -1;
        if (curIndex < 0 || curIndex >= currentList.size()) return -1;
        if (fresh == null || fresh.size() < 2) return -1;   // 新数据少于 2 源：无意义
        PlayerSession.SourceData cur = currentList.get(curIndex);
        int newIdx = indexOfId(fresh, cur.id);
        if (newIdx < 0) return -1;                          // 新数据里没当前源 ⇒ 不换
        ArrayList<PlayerSession.SourceData> copy = new ArrayList<>(fresh);
        copy.set(newIdx, cur);
        currentList.clear();
        currentList.addAll(copy);
        return newIdx;
    }

    /**
     * 异步拉全量源：GET {apiBase}/films/{filmId}/play → 解析 → 主线程回调。
     * 回调**总会**被调一次（失败 sources=null）—— 调用方据此清掉 in-flight 标记。
     */
    public static void fetchAsync(String apiBase, String filmId,
                                  OkHttpClient client, Callback cb) {
        if (cb == null) return;
        if (apiBase == null || apiBase.trim().isEmpty() || filmId == null || filmId.isEmpty()) {
            cb.onDone(null);
            return;
        }
        Thread t = new Thread(() -> {
            ArrayList<PlayerSession.SourceData> out = null;
            try {
                String base = apiBase.trim().replaceAll("/+$", "");
                String url = base + "/films/" + filmId + "/play";
                Request req = new Request.Builder().url(url)
                        .header("User-Agent", PlayerActivity.MEDIA_UA).build();
                OkHttpClient c = client != null ? client : new OkHttpClient();
                try (Response resp = c.newCall(req).execute()) {
                    if (resp.isSuccessful() && resp.body() != null) {
                        String body = resp.body().string();
                        ArrayList<PlayerSession.SourceData> parsed = parsePlayResponse(body);
                        if (!parsed.isEmpty()) {
                            out = parsed;
                            remember(filmId, parsed); // 进程内存缓存（不落文件）
                        }
                    }
                }
            } catch (Exception ignore) {
            }
            final ArrayList<PlayerSession.SourceData> result = out;
            new Handler(Looper.getMainLooper()).post(() -> cb.onDone(result));
        }, "jc-sources-fetch");
        t.setDaemon(true);
        t.start();
    }
}