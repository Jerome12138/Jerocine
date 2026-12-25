package com.jerocine.player;

import android.content.Intent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;

/**
 * Intent 解析 — 多源(v3) / 单源 playlist(v2) / 单 URL 三种启动模式.
 *
 * 只负责"把 Intent 解析成片源与播放列表", 实际装载统一交给
 * {@link PlayerSession#loadPlaylistIntoPlayer}; 本类不碰 player, 与其它 helper 无互相引用.
 */
public class PlayerSourceHelper {

    private static final int SOURCES_INVALID = 0;
    private static final int SOURCES_LOADED = 1;
    private static final int SOURCES_EMPTY = 2;

    private final PlayerSession session;

    public PlayerSourceHelper(PlayerSession session) {
        this.session = session;
    }

    /** 解析 Intent 启动: 优先级 sources_json (v3 多源) > playlist (v2 单源) > 单 URL. */
    void startFromIntent(Intent intent) {
        int startIndex = intent.getIntExtra(PlayerActivity.EXTRA_START_INDEX, 0);
        long resumeMs = intent.getLongExtra(PlayerActivity.EXTRA_RESUME_MS, 0L);
        session.lastMediaItemIndex = startIndex;
        // Q③: 直播标志(EXTRA_IS_LIVE) → session。缺省 false = 旧载荷向后兼容(按 VOD 处理)。
        // 本地文件模式(ACTION_VIEW)不经此处, isLive 恒 false —— 本地文件没有直播语义。
        session.isLive = intent.getBooleanExtra(PlayerActivity.EXTRA_IS_LIVE, false);

        // v3: 多源模式
        // 大载荷（超 Binder 事务上限）会落文件、Intent 只带路径 ⇒ 统一用 PlayerPayloadStore.load 读
        // （2026-12-18 投影仪实测：627KB 的 sources_json 直接走 extras → TransactionTooLargeException 闪退）
        String sourcesJson = PlayerPayloadStore.load(intent);
        if (sourcesJson != null && !sourcesJson.isEmpty()) {
            int result = parseSources(sourcesJson,
                    intent.getStringExtra(PlayerActivity.EXTRA_CURRENT_SOURCE_ID));
            if (result == SOURCES_LOADED) {
                session.loadSourceIntoPlayer(session.currentSourceIndex, startIndex, resumeMs);
                return;
            }
            if (result == SOURCES_EMPTY) {
                session.host().finishPlayer();
                return;
            }
            // SOURCES_INVALID: JSON 异常 → 继续按 v2 / 单 URL 兼容处理
        }

        // v2: 单源 playlist
        ArrayList<String> urls = intent.getStringArrayListExtra(PlayerActivity.EXTRA_PLAYLIST_URLS);
        ArrayList<String> titles = intent.getStringArrayListExtra(PlayerActivity.EXTRA_PLAYLIST_TITLES);
        if (urls != null && !urls.isEmpty()) {
            session.loadPlaylistIntoPlayer(urls, titles, startIndex, resumeMs, false);
            return;
        }

        // 兼容单 URL: 直接用原始地址起播(单 URL 模式不做代理包装)
        String url = intent.getStringExtra(PlayerActivity.EXTRA_URL);
        String title = intent.getStringExtra(PlayerActivity.EXTRA_TITLE);
        if (url == null || url.isEmpty()) {
            session.host().finishPlayer();
            return;
        }
        session.loadPlaylistIntoPlayer(
                Collections.singletonList(url),
                Collections.singletonList(title != null ? title : ""),
                0, resumeMs, true);
    }

    /** 解析多源 JSON. 返回 SOURCES_LOADED / SOURCES_EMPTY / SOURCES_INVALID. */
    private int parseSources(String sourcesJson, String currentId) {
        try {
            session.sourceList.clear();
            JSONArray arr = new JSONArray(sourcesJson);
            int curIdx = 0;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject src = arr.getJSONObject(i);
                PlayerSession.SourceData sd = new PlayerSession.SourceData();
                sd.id = src.optString("id", "");
                sd.name = src.optString("name", "源 " + (i + 1));
                sd.tier = src.optString("tier", ""); // 质量档位（2026-12-25，老载荷不带 → ""）
                sd.resolution = src.optString("resolution", ""); // 主分辨率（2026-12-25）
                JSONArray eps = src.optJSONArray("episodes");
                if (eps != null) {
                    for (int j = 0; j < eps.length(); j++) {
                        JSONObject ep = eps.getJSONObject(j);
                        String u = ep.optString("url", "");
                        if (u.isEmpty()) continue;
                        sd.urls.add(u);
                        sd.titles.add(ep.optString("title", ""));
                        // F1（2026-11-11 评审）：裸集名（老载荷不带 ⇒ 空串 ⇒ 原生侧不产 epid，宁缺勿错）
                        sd.rawTitles.add(ep.optString("rawTitle", ""));
                        // P1-1b / U3-android：服务端下发的集身份（老调用方不带 ⇒ 空串）
                        sd.epids.add(ep.optString("epid", ""));
                    }
                }
                session.sourceList.add(sd);
                if (currentId != null && currentId.equals(sd.id)) curIdx = i;
            }
            if (session.sourceList.isEmpty()) return SOURCES_EMPTY;
            session.currentSourceIndex = Math.max(0, Math.min(curIdx, session.sourceList.size() - 1));
            return SOURCES_LOADED;
        } catch (Exception e) {
            return SOURCES_INVALID;
        }
    }
}
