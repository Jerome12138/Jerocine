package com.jerocine.player;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.List;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * 源测速结果上报（2026-12-25）—— 每次「测速」一轮，把每源结果（ok/elapsedMs）报到服务端
 * {@code POST {apiBase}/source-speed/samples}，服务端落库 source_speed_sample（30 天滚动保留），
 * 供「采集源管理」页标记每源近 30 天延时 P90。
 *
 * <p>fire-and-forget：独立守护线程发一次请求，任何失败静默（测速主流程不受影响）。
 * 带 sourceId（**采集源 id**，如 src_lz —— sources[].id 是「采集源id:playFrom」复合键，
 * 这里取 ':' 前段归一，否则服务端按采集源 id 校不中会整批丢弃）+ ok + elapsedMs
 * （每 5 秒内容下载耗时 ms, 2026-12-28 与 web 同口径）+ resolution（探测解析到的分辨率，
 * 空不传）；不带 URL。
 */
public final class SourceSpeedReporter {

    private SourceSpeedReporter() {}

    /**
     * 构建上报 JSON：{@code {"samples":[{"sourceId":"src_lz","ok":true,"elapsedMs":123,"resolution":"1920x1080"}]}}。
     * results 与 sources 同序同长；越界/空 id 跳过；负耗时夹到 0（超时兜底值 -1）。
     * sourceId 取复合键 ':' 前段（采集源 id）；resolution 空串不写该字段。
     */
    static String buildJson(List<PlayerSession.SourceData> sources,
                            List<SourceSpeedRanker.Result> results) {
        JsonArray arr = new JsonArray();
        if (sources != null && results != null) {
            for (SourceSpeedRanker.Result r : results) {
                if (r == null || r.sourceIndex < 0 || r.sourceIndex >= sources.size()) continue;
                PlayerSession.SourceData sd = sources.get(r.sourceIndex);
                String id = canonicalSourceId(sd == null ? null : sd.id);
                if (id == null || id.isEmpty()) continue;
                JsonObject o = new JsonObject();
                o.addProperty("sourceId", id);
                o.addProperty("ok", r.ok);
                o.addProperty("elapsedMs", Math.max(0L, r.elapsedMs));
                if (r.resolution != null && !r.resolution.isEmpty()) {
                    o.addProperty("resolution", r.resolution);
                }
                arr.add(o);
            }
        }
        JsonObject root = new JsonObject();
        root.add("samples", arr);
        return root.toString();
    }

    /** 视频源 id 复合键（采集源id:playFrom）→ 采集源 id（':' 前段）；无 ':' 原样返回。 */
    static String canonicalSourceId(String id) {
        if (id == null) return null;
        int i = id.indexOf(':');
        return i > 0 ? id.substring(0, i) : id;
    }

    /** 异步上报（一轮测速一条请求）；失败/无样本静默。 */
    static void reportAsync(String apiBase, List<PlayerSession.SourceData> sources,
                            List<SourceSpeedRanker.Result> results, OkHttpClient client) {
        if (apiBase == null || apiBase.trim().isEmpty()) return;
        final String json = buildJson(sources, results);
        if (json == null || json.endsWith("\"samples\":[]}")) return; // 无样本不上报
        Thread t = new Thread(() -> {
            try {
                String base = apiBase.trim().replaceAll("/+$", "");
                Request req = new Request.Builder()
                        .url(base + "/source-speed/samples")
                        .header("User-Agent", PlayerActivity.MEDIA_UA)
                        .post(RequestBody.create(
                                MediaType.parse("application/json; charset=utf-8"), json))
                        .build();
                OkHttpClient c = client != null ? client : new OkHttpClient();
                try (Response resp = c.newCall(req).execute()) {
                    // 忽略响应内容（fire-and-forget）
                }
            } catch (Exception ignore) {
            }
        }, "jc-speed-report");
        t.setDaemon(true);
        t.start();
    }
}