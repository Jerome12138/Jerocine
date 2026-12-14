package com.jerocine.shell.vm

import com.jerocine.shell.vm.*

import com.jerocine.shell.data.FilmFilters
import com.jerocine.shell.data.FilterTag
import org.junit.Assert.assertEquals
import org.junit.Test

class CategoryLibraryModelTest {
    @Test
    fun mapsServerOrderTitlesOptionsAndSelection() {
        val content = CategoryLibraryContent(
            filters = FilmFilters(
                titles = mapOf("Area" to "地区", "Year" to "年份"),
                tags = mapOf(
                    "Area" to listOf(FilterTag("全部", ""), FilterTag("大陆", "大陆")),
                    "Year" to listOf(FilterTag("2026", "2026")),
                ),
                sortList = listOf("Area", "Missing", "Year"),
            ),
            selections = mapOf("Area" to "大陆"),
        )

        val groups = categoryFilterGroups(content)

        assertEquals(listOf("Area", "Year"), groups.map { it.key })
        assertEquals(listOf("地区", "年份"), groups.map { it.title })
        assertEquals("大陆", groups.first().current)
        assertEquals(listOf("全部", "大陆"), groups.first().options.map { it.name })
    }

    /**
     * 「全部」补在哪：筛选补、排序不补（2026-12-14 用户口径）。
     *
     * 事实依据：线上 `GET /v1/categories/1/filters` 的 7 个维度**都不含「全部」**
     * （Area 首项=美国、Year 首项=2027、Sort 首项=热度优先），所以筛选维度必须由客户端补，
     * 否则用户无法把条件清回「不限」；而 Sort 是单选恒有值，补「全部」没有语义。
     */
    @Test
    fun sortDimensionHasNoAllOptionButFiltersDo() {
        val content = CategoryLibraryContent(
            filters = FilmFilters(
                tags = mapOf(
                    "Area" to listOf(FilterTag("美国", "美国"), FilterTag("大陆", "大陆")),
                    "Sort" to listOf(FilterTag("热度优先", "hot"), FilterTag("最近更新", "new")),
                ),
                sortList = listOf("Area", "Sort"),
            ),
        )

        val groups = categoryFilterGroups(content).associateBy { it.key }

        assertEquals(
            listOf("全部", "美国", "大陆"),
            groups.getValue("Area").options.map { it.name },
        )
        assertEquals(
            "排序维度不得出现「全部」（单选恒有值，补它只会让人以为可以不排序）",
            listOf("热度优先", "最近更新"),
            groups.getValue("Sort").options.map { it.name },
        )
    }
}
