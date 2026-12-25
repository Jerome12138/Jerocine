package com.jerocine.shell.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 历史卡「看到第几集」的文案（2026-12-15 用户反馈："集名显示只有数字了"）。
 *
 * 服务端下发的 `episode` 有两种形态：真实集名（原样显示）或**裸序号**（要补成「第 N 集」）。
 * 另外 `0` 是"还没看到某集"的占位，显示「第 0 集」没有意义，退回按 episodeIndex 推算。
 */
class HistoryEpisodeLabelTest {

    private fun item(episode: Any?, episodeIndex: Int = 0) = HistoryItem(
        mid = 1,
        name = "片名",
        cover = "",
        episode = episode?.let { kotlinx.serialization.json.JsonPrimitive(it.toString()) },
        episodeIndex = episodeIndex,
    )

    @Test
    fun `裸序号是 0 基下标 显示要 +1`() {
        // 2026-12-25 真机: 看到第 8 集(下标 7) 近期历史却显示「第 7 集」——
        // 服务端 episode 存的是 POST 的 episodeIndex（0 基），对齐 web episodeLabel
        assertEquals("第 4 集", item("3").episodeLabel())
        assertEquals("第 42 集", item("41").episodeLabel())
        assertEquals("第 8 集", item("7").episodeLabel())
    }

    @Test
    fun `0 退回按 episodeIndex 推出来的集号`() {
        // episodeIndex 是 0 基下标：index=2 ⇒ 第 3 集
        assertEquals("第 3 集", item("0", episodeIndex = 2).episodeLabel())
    }

    @Test
    fun `真实集名原样显示 不加壳子`() {
        assertEquals("EP12", item("EP12").episodeLabel())
        assertEquals("第 10 期", item("第 10 期").episodeLabel())
        assertEquals("2026-08-12期", item("2026-08-12期").episodeLabel())
    }

    @Test
    fun `空值按 episodeIndex 兜底`() {
        assertEquals("第 1 集", item(null, episodeIndex = 0).episodeLabel())
        assertEquals("第 5 集", item("", episodeIndex = 4).episodeLabel())
    }
}
