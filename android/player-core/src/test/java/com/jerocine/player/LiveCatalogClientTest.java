package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 直播目录客户端（catalog 模式）单测。
 *
 * <p>为什么钉死这些规则：播放器现在**自己**拉源与频道，规则错了表现是「源列空 / 频道空 /
 * 点了没反应」，两个壳共用同一段代码，出问题时很难看出是接口变了还是端上判错了。
 *
 * <p>注：JSON 解析本体走 org.json（Android 运行时才有），JVM 单测环境没有它的实现，
 * 所以把**规则**抽成 channelOrNull / sourceOrNull 纯函数来测 —— 与 MiguResolver 的
 * OrgJsonParser 同一套做法。
 */
public class LiveCatalogClientTest {

    // ============================ 频道准入规则 ============================

    @Test
    public void channel_blankUrlRejected() {
        // 空 url = 点了没反应的死行，必须拦掉
        assertNull(LiveCatalogClient.channelOrNull("坏行", "央视", "", "", "", null));
        assertNull(LiveCatalogClient.channelOrNull("坏行", "央视", null, "", "", null));
    }

    @Test
    public void channel_deadLinkHidden() {
        // 探源明确失败才隐藏；null（未知）照常显示
        assertNull(LiveCatalogClient.channelOrNull("死链", "央视", "http://x/1.m3u8", "", "", Boolean.FALSE));
        assertTrue(LiveCatalogClient.channelOrNull("未知", "央视", "http://x/1.m3u8", "", "", null) != null);
        assertTrue(LiveCatalogClient.channelOrNull("活着", "央视", "http://x/1.m3u8", "", "", Boolean.TRUE) != null);
    }

    @Test
    public void channel_keepsAllFields() {
        LiveCatalogClient.Channel c = LiveCatalogClient.channelOrNull(
                "CCTV1综合", "央视", "migu://608807420?f=flv", "cctv1", "CCTV1", Boolean.TRUE);
        assertEquals("CCTV1综合", c.name);
        assertEquals("央视", c.group);
        assertEquals("migu://608807420?f=flv", c.url);
        assertEquals("cctv1", c.tvgId);
        assertEquals("CCTV1", c.tvgName);
    }

    @Test
    public void channel_tvgNameFallsBackToName() {
        // EPG 匹配兜底键：没有 tvgName 就用频道名
        LiveCatalogClient.Channel c = LiveCatalogClient.channelOrNull(
                "东方卫视", "卫视", "http://x/a.m3u8", "", "", null);
        assertEquals("东方卫视", c.tvgName);
    }

    @Test
    public void channel_nullFieldsBecomeEmpty() {
        LiveCatalogClient.Channel c = LiveCatalogClient.channelOrNull(
                null, null, "http://x/a.m3u8", null, null, null);
        assertEquals("", c.name);
        assertEquals("", c.group);
        assertEquals("", c.tvgId);
        assertEquals("", c.tvgName);
    }

    // ============================ 源准入规则 ============================

    @Test
    public void source_requiresPositiveId() {
        assertNull(LiveCatalogClient.sourceOrNull(0, "零"));
        assertNull(LiveCatalogClient.sourceOrNull(-1, "负"));
        assertEquals(4L, LiveCatalogClient.sourceOrNull(4, "咪咕直播").id);
    }

    @Test
    public void source_emptyNameFallsBackToId() {
        assertEquals("源 7", LiveCatalogClient.sourceOrNull(7, "").name);
        assertEquals("源 7", LiveCatalogClient.sourceOrNull(7, null).name);
    }

    // ============================ 请求地址 ============================

    @Test
    public void fetch_buildsApiPathsAndTrimsTrailingSlash() throws IOException {
        List<String> seen = new ArrayList<>();
        LiveCatalogClient client = new LiveCatalogClient("https://api.example.com/api/v1/", url -> {
            seen.add(url);
            return "{}";
        });
        assertTrue(client.isConfigured());
        client.fetchSources();
        client.fetchChannels(1);
        assertEquals("https://api.example.com/api/v1/live/sources", seen.get(0));
        assertEquals("https://api.example.com/api/v1/live/sources/1/channels", seen.get(1));
    }

    @Test
    public void fetch_withoutApiBaseIsNoop() throws IOException {
        List<String> seen = new ArrayList<>();
        LiveCatalogClient client = new LiveCatalogClient("  ", url -> {
            seen.add(url);
            return "{}";
        });
        assertFalse(client.isConfigured());
        assertTrue(client.fetchSources().isEmpty());
        assertTrue(client.fetchChannels(1).isEmpty());
        assertTrue(seen.isEmpty());
    }

    @Test
    public void fetch_propagatesIoErrorForCallerToDecide() {
        LiveCatalogClient client = new LiveCatalogClient("https://x/api/v1", url -> {
            throw new IOException("boom");
        });
        try {
            client.fetchSources();
            assertTrue("应当把 IO 异常抛给调用方（由播放器决定提示/换源）", false);
        } catch (IOException expected) {
            assertEquals("boom", expected.getMessage());
        }
    }
}
