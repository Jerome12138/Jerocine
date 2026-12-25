package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;

/**
 * 全量片源自取（PlayerSourcesRemote）纯逻辑：解析 /films/{mid}/play 响应 + 合并进 session.sourceList。
 *
 * 背景（2026-12-18）：壳层只传当前源 → 播放器拉 /films/{mid}/play 补全其余源；
 * 解析口径必须与壳层 buildNativePlayerPayload 一致（url 空的集跳过 / title=「片名 · 集名」/epid）。
 */
public class PlayerSourcesRemoteTest {

    private static final String PLAY_JSON = "{"
            + "\"detail\":{\"mid\":155858,\"name\":\"两京十五日\",\"sources\":["
            + "{\"id\":\"src_lz:lzm3u8\",\"name\":\"lz\",\"tier\":\"preferred\",\"resolution\":\"1920x1080\",\"episodes\":["
            + "{\"episode\":\"第1集\",\"link\":\"https://v.example.com/1.m3u8\",\"epid\":\"e-1\"},"
            + "{\"episode\":\"第2集\",\"link\":\"\",\"epid\":\"\"},"
            + "{\"episode\":\"第3集\",\"link\":\"https://v.example.com/3.m3u8\",\"epid\":\"e-3\"}"
            + "]},"
            + "{\"id\":\"src_md:modum3u8\",\"name\":\"md\",\"episodes\":["
            + "{\"episode\":\"第1集\",\"link\":\"https://v.example.com/m1.m3u8\",\"epid\":\"m-1\"}"
            + "]},"
            + "{\"id\":\"src_empty:xx\",\"name\":\"空源\",\"episodes\":[]}"
            + "]},"
            + "\"currentSource\":\"src_lz:lzm3u8\""
            + "}";

    @Test
    public void parsePlayResponse_matchesShellPayloadConvention() {
        ArrayList<PlayerSession.SourceData> out = PlayerSourcesRemote.parsePlayResponse(PLAY_JSON);
        assertEquals("空源（episodes 空）应被过滤", 2, out.size());

        PlayerSession.SourceData lz = out.get(0);
        assertEquals("src_lz:lzm3u8", lz.id);
        assertEquals("lz", lz.name);
        assertEquals("url 空的集应跳过", 2, lz.urls.size());
        assertEquals("https://v.example.com/1.m3u8", lz.urls.get(0));
        assertEquals("https://v.example.com/3.m3u8", lz.urls.get(1));
        assertEquals("片名 · 集名", "两京十五日 · 第1集", lz.titles.get(0));
        assertEquals("第1集", lz.rawTitles.get(0));
        assertEquals("e-1", lz.epids.get(0));
        assertEquals("e-3", lz.epids.get(1));
        // 2026-12-25 质量档位透传; 第二源没带 tier 字段 → 空串(未评)
        assertEquals("preferred", lz.tier);
        assertEquals("", out.get(1).tier);
        // 2026-12-25 主分辨率透传; 第二源没带 → 空串
        assertEquals("1920x1080", lz.resolution);
        assertEquals("", out.get(1).resolution);

        assertEquals("src_md:modum3u8", out.get(1).id);
        assertEquals(1, out.get(1).urls.size());
    }

    @Test
    public void parsePlayResponse_garbageReturnsEmpty() {
        assertTrue(PlayerSourcesRemote.parsePlayResponse(null).isEmpty());
        assertTrue(PlayerSourcesRemote.parsePlayResponse("").isEmpty());
        assertTrue(PlayerSourcesRemote.parsePlayResponse("not json").isEmpty());
        assertTrue(PlayerSourcesRemote.parsePlayResponse("{}").isEmpty());
        assertTrue(PlayerSourcesRemote.parsePlayResponse("{\"detail\":{}}").isEmpty());
    }

    @Test
    public void indexOfId_findsOrMinusOne() {
        ArrayList<PlayerSession.SourceData> list = PlayerSourcesRemote.parsePlayResponse(PLAY_JSON);
        assertEquals(0, PlayerSourcesRemote.indexOfId(list, "src_lz:lzm3u8"));
        assertEquals(1, PlayerSourcesRemote.indexOfId(list, "src_md:modum3u8"));
        assertEquals(-1, PlayerSourcesRemote.indexOfId(list, "不存在"));
        assertEquals(-1, PlayerSourcesRemote.indexOfId(list, null));
    }

    @Test
    public void memoryCache_rememberRecallByFilm() {
        PlayerSourcesRemote.clearMemoryCache();
        ArrayList<PlayerSession.SourceData> list = PlayerSourcesRemote.parsePlayResponse(PLAY_JSON);
        PlayerSourcesRemote.remember("155858", list);

        ArrayList<PlayerSession.SourceData> got = PlayerSourcesRemote.recall("155858");
        assertNotNull(got);
        assertEquals(2, got.size());
        assertEquals("src_lz:lzm3u8", got.get(0).id);

        // 另一片 → 不给（单槽只留最近一片）
        assertTrue(PlayerSourcesRemote.recall("999") == null);
        // 返回新的外层列表：外层改（add/clear）不影响缓存
        got.clear();
        assertEquals(2, PlayerSourcesRemote.recall("155858").size());

        // 空/非法不入缓存
        PlayerSourcesRemote.clearMemoryCache();
        PlayerSourcesRemote.remember("155858", new ArrayList<>());
        assertTrue(PlayerSourcesRemote.recall("155858") == null);
        PlayerSourcesRemote.remember(null, list);
        assertTrue(PlayerSourcesRemote.recall("155858") == null);
    }

    @Test
    public void mergeInPlace_keepsCurrentObjectAndFindsNewIndex() {
        // 当前状态：载荷只有当前源（壳层瘦身后的形态）
        PlayerSession.SourceData cur = new PlayerSession.SourceData();
        cur.id = "src_md:modum3u8";
        cur.name = "md";
        cur.urls.add("https://v.example.com/m1.m3u8");
        cur.titles.add("两京十五日 · 第1集");
        ArrayList<PlayerSession.SourceData> current = new ArrayList<>();
        current.add(cur);

        ArrayList<PlayerSession.SourceData> fresh = PlayerSourcesRemote.parsePlayResponse(PLAY_JSON);
        int idx = PlayerSourcesRemote.mergeInPlace(current, 0, fresh);

        assertEquals("未在 fresh 里找到当前源前的 index", 1, idx);
        assertEquals(2, current.size());
        assertEquals("src_lz:lzm3u8", current.get(0).id);
        assertEquals("src_md:modum3u8", current.get(1).id);
        assertSame("当前源对象必须保持原样（正在播的那份）", cur, current.get(1));
    }

    @Test
    public void mergeInPlace_guards() {
        PlayerSession.SourceData cur = new PlayerSession.SourceData();
        cur.id = "src_lz:lzm3u8";
        ArrayList<PlayerSession.SourceData> current = new ArrayList<>();
        current.add(cur);

        // fresh 少于 2 源 → 无意义，不换
        ArrayList<PlayerSession.SourceData> one = new ArrayList<>();
        PlayerSession.SourceData only = new PlayerSession.SourceData();
        only.id = "src_lz:lzm3u8";
        one.add(only);
        assertEquals(-1, PlayerSourcesRemote.mergeInPlace(current, 0, one));
        assertEquals(1, current.size());

        // fresh 里没有当前源 id → 不换（宁可不换）
        ArrayList<PlayerSession.SourceData> two = PlayerSourcesRemote.parsePlayResponse(PLAY_JSON);
        PlayerSession.SourceData curUnknown = new PlayerSession.SourceData();
        curUnknown.id = "src_not_exist";
        ArrayList<PlayerSession.SourceData> cur2 = new ArrayList<>();
        cur2.add(curUnknown);
        assertEquals(-1, PlayerSourcesRemote.mergeInPlace(cur2, 0, two));
        assertEquals(1, cur2.size());
        assertEquals("src_not_exist", cur2.get(0).id);

        // 空列表 / 越界下标
        assertEquals(-1, PlayerSourcesRemote.mergeInPlace(new ArrayList<>(), 0, two));
        assertEquals(-1, PlayerSourcesRemote.mergeInPlace(current, 5, two));
        assertEquals(-1, PlayerSourcesRemote.mergeInPlace(current, 0, null));
    }
}