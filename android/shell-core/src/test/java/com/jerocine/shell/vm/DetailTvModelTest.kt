package com.jerocine.shell.vm

import com.jerocine.shell.vm.*

import com.jerocine.shell.data.FilmDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailTvModelTest {
    @Test
    fun derivesWebTvDetailChipsMetaAndCleanSummary() {
        val detail = FilmDetail(
            year = 2026,
            cName = "电影",
            area = "大陆",
            classTag = "动作, 悬疑 / 犯罪 科幻 战争 喜剧",
            remarks = "更新至10集",
            language = "国语",
            director = "张三,李四/王五",
            actor = "演员一,演员二",
            content = "<p>第一行&nbsp;</p><br>第二行&amp;更多"
        )

        val model = deriveDetailTvModel(detail)

        assertEquals(listOf("2026", "电影", "大陆", "动作", "悬疑", "犯罪"), model.chips)
        assertEquals(
            listOf(
                DetailTvMeta("状态", "更新至10集"),
                DetailTvMeta("语言", "国语"),
                DetailTvMeta("导演", "张三 / 李四 / 王五"),
            ),
            model.meta
        )
        assertEquals("第一行 第二行&更多", model.summary)
    }

    /**
     * 2026-12-13：上映日期 + 热度（用户第 4 条）。
     *
     * 这两项 web 一直能显示、安卓不能，根因不在接口：后端 `FilmDetail` 一直返回
     * pubDate / hotRank / hotBoard，是安卓模型类没声明这三个字段，被
     * `ignoreUnknownKeys=true` 静默丢掉。本用例锁住「模型补完后能真的读出来」。
     */
    @Test
    fun readsUpAndHotFieldsThatWerePreviouslyDropped() {
        val detail = FilmDetail(
            name = "某综艺",
            pubDate = "2026-10-22",
            hotRank = 2,
            hotBoard = "热门综艺",
        )

        val model = deriveDetailTvModel(detail)

        // 上映排第一项（web 顺序：上映 → 状态 → 语言）
        assertEquals(DetailTvMeta("上映", "2026-10-22"), model.meta.first())
        assertEquals("豆瓣·热门综艺 No.2", model.hotBadge)
    }

    @Test
    fun omitsUpAndHotWhenAbsent() {
        val model = deriveDetailTvModel(FilmDetail(name = "无数据"))
        // 字段为空时不凭空造行（宁缺勿错）
        assertTrue("没有上映日期就不该出现「上映」行", model.meta.none { it.label == "上映" })
        assertEquals("", model.hotBadge)
    }
}
