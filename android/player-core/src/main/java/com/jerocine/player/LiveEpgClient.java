package com.jerocine.player;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 直播节目单（EPG）拉取客户端。
 *
 * <p>按需拉**当前频道**的节目单（不是整源），省流量也更准：EPG 的 now/next 随时间变化，
 * 预取整源会很快过期。接口：{@code GET {apiBase}/live/sources/{id}/epg?tvgId=&tvgName=&name=}。
 *
 * <p>失败/无数据一律回调空列表 —— 指南列据此**不渲染**（与「无数据不渲染」口径一致），
 * 不弹错、不阻塞播放。回调切回主线程，调用方可直接更新视图。
 *
 * <p>同类请求会取消上一次（快速连续切台时避免旧频道节目单后到覆盖新频道）。
 */
final class LiveEpgClient {

    /** 结果回调（主线程）。programmes 为空表示无节目单，调用方应清空指南列。 */
    interface ResultCallback {
        void onResult(List<LiveGuide.Programme> programmes);
    }

    private final OkHttpClient http;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Call inFlight;

    LiveEpgClient(OkHttpClient http) {
        this.http = http;
    }

    /**
     * 拉取指定频道节目单。
     *
     * @param apiBase  到 /api/v1 的根（无尾斜杠）；空表示不拉
     * @param sourceId 直播源 id
     * @param tvgId    EPG 首选键（可空）
     * @param tvgName  兜底键（可空）
     * @param name     频道名（最后兜底，可空）
     */
    void fetch(String apiBase, String sourceId, String tvgId, String tvgName, String name,
               ResultCallback cb) {
        cancel();
        String base = apiBase == null ? "" : apiBase.trim();
        if (base.isEmpty() || sourceId == null || sourceId.isEmpty()) {
            cb.onResult(new ArrayList<>());
            return;
        }
        String url = buildUrl(base, sourceId, tvgId, tvgName, name);
        Request req = new Request.Builder().url(url).get().build();
        inFlight = http.newCall(req);
        inFlight.enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                if (call.isCanceled()) return;
                main.post(() -> cb.onResult(new ArrayList<>()));
            }

            @Override
            public void onResponse(Call call, Response response) {
                List<LiveGuide.Programme> out = new ArrayList<>();
                try (ResponseBody body = response.body()) {
                    if (response.isSuccessful() && body != null) {
                        out = parse(body.string());
                    }
                } catch (Exception ignore) {
                    // 解析失败按无数据处理：指南列不渲染，不影响播放
                }
                List<LiveGuide.Programme> result = out;
                main.post(() -> cb.onResult(result));
            }
        });
    }

    /** 取消在途请求（切台/关闭浮层/退出时调用）。 */
    void cancel() {
        if (inFlight != null) {
            inFlight.cancel();
            inFlight = null;
        }
    }

    private static String buildUrl(String base, String sourceId, String tvgId,
                                   String tvgName, String name) {
        StringBuilder sb = new StringBuilder(base);
        if (!base.endsWith("/api/v1")) {
            // 允许调用方传站点根：统一补到 /api/v1
            if (!base.endsWith("/api")) sb.append("/api");
            sb.append("/v1");
        }
        sb.append("/live/sources/").append(sourceId).append("/epg");
        List<String> qs = new ArrayList<>();
        if (tvgId != null && !tvgId.isEmpty()) qs.add("tvgId=" + enc(tvgId));
        if (tvgName != null && !tvgName.isEmpty()) qs.add("tvgName=" + enc(tvgName));
        if (name != null && !name.isEmpty()) qs.add("name=" + enc(name));
        if (!qs.isEmpty()) sb.append('?').append(String.join("&", qs));
        return sb.toString();
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return "";
        }
    }

    /** 解析接口响应：只取 programs（now/next 由客户端按当前时间自行判定，避免时钟漂移）。 */
    static List<LiveGuide.Programme> parse(String json) {
        List<LiveGuide.Programme> out = new ArrayList<>();
        try {
            JSONObject root = new JSONObject(json);
            JSONArray arr = root.optJSONArray("programs");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String title = o.optString("title", "");
                long start = o.optLong("startMs", 0L);
                long stop = o.optLong("stopMs", 0L);
                if (title.isEmpty() || stop <= start) continue;
                out.add(new LiveGuide.Programme(title, start, stop));
            }
        } catch (Exception ignore) {
            // 坏 JSON 当作无节目单
        }
        return out;
    }
}
