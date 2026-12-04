package com.jerocine.player;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 直播目录拉取（源列表 + 各源频道列表）。
 *
 * <p><b>为什么拉取逻辑放在播放器内</b>（2026-12-04 用户拍板）：两个壳（原生壳 / Web 壳）
 * 以前各自先拉一遍「全部源 × 全部频道」，凑齐才拉起播放器，冷启动要等 3~4 秒，点「直播」
 * 卡片后像是没反应。改成播放器一启动就显示、自己拉数据，并且**先拉上次看的那个源**立刻
 * 起播、其余源在后台补 —— 于是两端逻辑天然一致，壳层只剩「启动播放器」一件事。
 *
 * <p>纯解析部分是静态方法（JVM 单测直接喂 JSON 字符串），网络部分只依赖 {@link Fetcher}。
 */
final class LiveCatalogClient {

    /** HTTP 取文本（loader 线程同步调用）。 */
    interface Fetcher {
        String get(String url) throws IOException;
    }

    /** 一个直播源。 */
    static final class Source {
        final long id;
        final String name;

        Source(long id, String name) {
            this.id = id;
            this.name = name != null && !name.isEmpty() ? name : "源 " + id;
        }
    }

    /** 一个频道（字段与接口一一对应，不做推断）。 */
    static final class Channel {
        final String name;
        final String group;
        final String url;
        final String tvgId;
        final String tvgName;

        Channel(String name, String group, String url, String tvgId, String tvgName) {
            this.name = name;
            this.group = group;
            this.url = url;
            this.tvgId = tvgId;
            this.tvgName = tvgName;
        }
    }

    private final String apiBase; // 到 /api/v1，无尾斜杠
    private final Fetcher fetcher;

    LiveCatalogClient(String apiBase, Fetcher fetcher) {
        String base = apiBase == null ? "" : apiBase.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        this.apiBase = base;
        this.fetcher = fetcher;
    }

    boolean isConfigured() {
        return !apiBase.isEmpty() && fetcher != null;
    }

    List<Source> fetchSources() throws IOException {
        if (!isConfigured()) return new ArrayList<>();
        return parseSources(fetcher.get(apiBase + "/live/sources"));
    }

    List<Channel> fetchChannels(long sourceId) throws IOException {
        if (!isConfigured()) return new ArrayList<>();
        return parseChannels(fetcher.get(apiBase + "/live/sources/" + sourceId + "/channels"));
    }

    // ============================ 解析 ============================
    //
    // 分层：org.json 只做「字段搬运」，**规则**落在 channelOrNull / sourceOrNull 这两个纯函数里
    // （空 url 跳过、alive=false 隐藏、tvgName 回落频道名）。这样规则能被 JVM 单测钉死，
    // 与 MiguResolver 的 OrgJsonParser 同一套做法（单元测试环境没有 org.json 实现）。

    /**
     * 解析源列表。缺 id（或 id<=0）的条目跳过 —— 没有 id 就没法请求它的频道。
     */
    static List<Source> parseSources(@Nullable String json) {
        List<Source> out = new ArrayList<>();
        if (json == null || json.isEmpty()) return out;
        try {
            JSONObject root = new JSONObject(json);
            JSONArray arr = root.optJSONArray("sources");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject s = arr.optJSONObject(i);
                if (s == null) continue;
                Source src = sourceOrNull(s.optLong("id", -1L), s.optString("name", ""));
                if (src != null) out.add(src);
            }
        } catch (Exception e) {
            return new ArrayList<>(); // JSON 异常按「无源」处理，不抛给 UI
        }
        return out;
    }

    /** 解析频道列表（规则见 {@link #channelOrNull}）。 */
    static List<Channel> parseChannels(@Nullable String json) {
        List<Channel> out = new ArrayList<>();
        if (json == null || json.isEmpty()) return out;
        try {
            JSONObject root = new JSONObject(json);
            JSONArray arr = root.optJSONArray("channels");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject c = arr.optJSONObject(i);
                if (c == null) continue;
                Channel ch = channelOrNull(
                        c.optString("name", ""),
                        c.optString("group", ""),
                        c.optString("url", ""),
                        c.optString("tvgId", ""),
                        c.optString("tvgName", ""),
                        c.has("alive") ? Boolean.valueOf(c.optBoolean("alive", true)) : null);
                if (ch != null) out.add(ch);
            }
        } catch (Exception e) {
            return new ArrayList<>();
        }
        return out;
    }

    /**
     * 单条频道的准入规则（纯函数）。
     *
     * <ul>
     *   <li>空 url → null（放了会变成点了没反应的死行）；</li>
     *   <li>{@code alive=false} → null（探源明确失败才隐藏，未知状态照常显示，
     *       与 Web 端口径一致）；</li>
     *   <li>{@code tvgName} 为空 → 回落频道名（EPG 匹配兜底键，否则指南列永远匹配不上）。</li>
     * </ul>
     */
    static Channel channelOrNull(String name, String group, String url,
                                 String tvgId, String tvgName, @Nullable Boolean alive) {
        if (url == null || url.isEmpty()) return null;
        if (alive != null && !alive) return null;
        String n = name == null ? "" : name;
        String tn = (tvgName == null || tvgName.isEmpty()) ? n : tvgName;
        return new Channel(n, group == null ? "" : group, url,
                tvgId == null ? "" : tvgId, tn);
    }

    /** 单条源的准入规则：id 必须为正（否则无法请求频道）。 */
    static Source sourceOrNull(long id, String name) {
        if (id <= 0) return null;
        return new Source(id, name);
    }
}
