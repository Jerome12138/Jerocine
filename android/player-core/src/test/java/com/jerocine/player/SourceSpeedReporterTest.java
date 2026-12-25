package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 源测速上报 JSON 构建（2026-12-25）—— 只带 sourceId/ok/elapsedMs；越界/空 id 跳过；负耗时夹 0。
 */
public class SourceSpeedReporterTest {

    private static PlayerSession.SourceData src(String id) {
        PlayerSession.SourceData sd = new PlayerSession.SourceData();
        sd.id = id;
        return sd;
    }

    @Test
    public void buildJson_pairsByIndex_andIncludesAllFields() {
        List<PlayerSession.SourceData> sources = Arrays.asList(src("src_lz:lzm3u8"), src("src_bf"));
        List<SourceSpeedRanker.Result> results = Arrays.asList(
                new SourceSpeedRanker.Result(0, true, 456L, "1920x1080"),
                new SourceSpeedRanker.Result(1, false, 6000L));
        JsonObject root = JsonParser.parseString(
                SourceSpeedReporter.buildJson(sources, results)).getAsJsonObject();
        JsonArray arr = root.getAsJsonArray("samples");
        assertEquals(2, arr.size());
        JsonObject a = arr.get(0).getAsJsonObject();
        // 复合键 src_lz:lzm3u8 → 采集源 id src_lz（服务端按采集源 id 校验）
        assertEquals("src_lz", a.get("sourceId").getAsString());
        assertTrue(a.get("ok").getAsBoolean());
        assertEquals(456L, a.get("elapsedMs").getAsLong());
        assertEquals("1920x1080", a.get("resolution").getAsString());
        JsonObject b = arr.get(1).getAsJsonObject();
        assertEquals("src_bf", b.get("sourceId").getAsString());
        assertEquals(6000L, b.get("elapsedMs").getAsLong());
        // 无分辨率 → 不写 resolution 字段
        assertTrue(!b.has("resolution"));
    }

    @Test
    public void buildJson_skipsInvalidAndClampsNegative() {
        List<PlayerSession.SourceData> sources = Arrays.asList(src("src_lz"), src(""), src("src_bf"));
        List<SourceSpeedRanker.Result> results = new ArrayList<>();
        results.add(new SourceSpeedRanker.Result(0, false, -1L)); // 超时兜底 -1 → 夹 0
        results.add(new SourceSpeedRanker.Result(1, true, 100L));  // 空 id → 跳过
        results.add(new SourceSpeedRanker.Result(9, true, 100L));  // 越界 → 跳过
        results.add(new SourceSpeedRanker.Result(2, true, 300L));
        JsonArray arr = JsonParser.parseString(
                SourceSpeedReporter.buildJson(sources, results)).getAsJsonObject().getAsJsonArray("samples");
        assertEquals(2, arr.size());
        assertEquals("src_lz", arr.get(0).getAsJsonObject().get("sourceId").getAsString());
        assertEquals(0L, arr.get(0).getAsJsonObject().get("elapsedMs").getAsLong());
        assertEquals("src_bf", arr.get(1).getAsJsonObject().get("sourceId").getAsString());
    }
}