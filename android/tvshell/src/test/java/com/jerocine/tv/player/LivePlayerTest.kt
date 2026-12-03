package com.jerocine.tv.player

import com.jerocine.tv.data.LiveChannel
import com.jerocine.tv.data.LiveSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 直播 → 原生播放器 payload（换源=源面板，切频道=集面板） */
class LivePlayerTest {

    private fun ch(name: String, group: String = "", url: String = "http://s/$name.m3u8") =
        LiveChannel(name = name, group = group, url = url)

    @Test
    fun mapsLiveSourcesToPlayerSourcesAndChannelsToEpisodes() {
        val sources = listOf(LiveSource(1, "iptv-org"), LiveSource(2, "Free-TV"))
        val map = mapOf(
            1L to listOf(ch("CCTV1"), ch("CCTV2")),
            2L to listOf(ch("CNN")),
        )

        val p = buildLivePlayerPayload(sources, map, currentSourceId = 1, startChannelIndex = 1)!!

        assertTrue(p.sourcesJson.contains("\"id\":\"1\""))
        assertTrue(p.sourcesJson.contains("CCTV1"))
        assertTrue(p.sourcesJson.contains("iptv-org"))
        assertEquals("1", p.currentSourceId)
        assertEquals(1, p.startIndex)
        // 非数字 filmId：原生壳 handlePlayerEvent 以 toLongOrNull 兜底 → 直播不写影视历史
        assertEquals("", p.filmId)
        assertEquals(0L, p.resumeMs)
        assertEquals(0L, p.skipIntroMs)
        // Q③: 直播载荷必须带 isLive=true → 播放器按它隐藏进度行/屏蔽 ±10s seek/短路预取
        assertTrue(p.isLive)
    }

    /** M4：频道分组（group-title）必须随 payload 传给 player-core，否则分类列拿不到真实分组。 */
    @Test
    fun carriesChannelGroupIntoEpisodes() {
        val sources = listOf(LiveSource(1, "iptv-org"))
        val map = mapOf(
            1L to listOf(ch("CCTV1", group = "央视"), ch("HunanTV", group = "卫视")),
        )

        val p = buildLivePlayerPayload(sources, map, currentSourceId = 1, startChannelIndex = 0)!!

        assertTrue(p.sourcesJson.contains("\"group\":\"央视\""))
        assertTrue(p.sourcesJson.contains("\"group\":\"卫视\""))
    }

    @Test
    fun livePayloadAlwaysFlagsIsLive() {
        val sources = listOf(LiveSource(1, "A"))
        val map = mapOf(1L to listOf(ch("c1")))

        val p = buildLivePlayerPayload(sources, map, currentSourceId = 1, startChannelIndex = 0)!!

        assertTrue(p.isLive)
    }

    @Test
    fun clampsStartIndexAndFallsBackToFirstSourceWhenCurrentMissing() {
        val sources = listOf(LiveSource(1, "A"), LiveSource(2, "B"))
        val map = mapOf(1L to listOf(ch("x")), 2L to listOf(ch("y1"), ch("y2")))

        val p = buildLivePlayerPayload(sources, map, currentSourceId = 999, startChannelIndex = 99)!!

        assertEquals("1", p.currentSourceId)
        assertEquals(0, p.startIndex)
    }

    @Test
    fun keepsEmptySourceVisibleButStartsOnPlayableOne() {
        // 2026-12-03 定稿：空源（咪咕上游降级时 0 频道）也保留在源列表里可见，
        // 但起播必须落在有频道的源上（空源 episodes.lastIndex = -1 会让 coerceIn 抛异常）
        val sources = listOf(LiveSource(1, "A"), LiveSource(2, "B"))
        val map = mapOf(1L to listOf(ch("x", url = "")), 2L to listOf(ch("y")))

        val p = buildLivePlayerPayload(sources, map, currentSourceId = 1, startChannelIndex = 0)!!

        assertEquals("2", p.currentSourceId)
        assertEquals(0, p.startIndex)
        // 空源仍然出现（否则用户会以为这个源根本没配）
        assertTrue(p.sourcesJson.contains("\"id\":\"1\""))
        assertTrue(p.sourcesJson.contains("\"id\":\"2\""))
    }

    @Test
    fun returnsNullWhenNoPlayableChannel() {
        assertNull(buildLivePlayerPayload(emptyList(), emptyMap(), currentSourceId = 0, startChannelIndex = 0))
        assertNull(
            buildLivePlayerPayload(
                sources = listOf(LiveSource(1, "A")),
                channelsBySource = mapOf(1L to listOf(ch("x", url = ""))),
                currentSourceId = 1,
                startChannelIndex = 0,
            )
        )
    }

    @Test
    fun blankChannelNameFallsBackToPlaceholder() {
        val p = buildLivePlayerPayload(
            sources = listOf(LiveSource(1, "A")),
            channelsBySource = mapOf(1L to listOf(LiveChannel(name = "", url = "http://s/u.m3u8"))),
            currentSourceId = 1,
            startChannelIndex = 0,
        )!!
        assertTrue(p.sourcesJson.contains("频道"))
    }
}
