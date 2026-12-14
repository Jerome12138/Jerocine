package com.jerocine.shell.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchHistoryTest {
    @Test
    fun addSearchHistory_trimsDeduplicatesIgnoringCaseAndMovesToFront() {
        val result = addSearchHistory(
            history = listOf("三体", "Matrix", "流浪地球"),
            keyword = " matrix ",
            limit = 3
        )

        assertEquals(listOf("matrix", "三体", "流浪地球"), result)
    }

    @Test
    fun addSearchHistory_ignoresBlankAndLimitsItems() {
        val unchanged = addSearchHistory(listOf("A"), "   ")
        val limited = addSearchHistory(listOf("A", "B"), "C", limit = 2)

        assertEquals(listOf("A"), unchanged)
        assertEquals(listOf("C", "A"), limited)
    }

    @Test
    fun removeSearchHistory_removesIgnoringCase() {
        val result = removeSearchHistory(listOf("三体", "Matrix"), "matrix")

        assertEquals(listOf("三体"), result)
    }

    @Test
    fun hotSearchKeywords_usesCategoryNamesAndLimitsItems() {
        val result = hotSearchKeywords(
            categories = listOf(
                NavCategory(name = "电影"),
                NavCategory(name = " "),
                NavCategory(name = "剧集"),
                NavCategory(name = "电影")
            ),
            limit = 2
        )

        assertEquals(listOf("电影", "剧集"), result)
    }

    @Test
    fun applySearchKeyboardKeyHandlesCharacterAndControls() {
        assertEquals("AB", applySearchKeyboardKey("A", "B"))
        assertEquals("A", applySearchKeyboardKey("AB", "BACKSPACE"))
        assertEquals("A ", applySearchKeyboardKey("A", "SPACE"))
        assertEquals("", applySearchKeyboardKey("AB", "CLEAR"))
    }

    /**
     * 前缀清理（2026-12-14）。
     * 真机截图里历史出现 XZJ / XZ / X 三条 —— 因为端侧「输入即搜」按停顿记历史。
     * 现在写入更长的词时清掉它的前缀，历史只剩一条真正要搜的词。
     */
    @Test
    fun removePrefixesOfDropsShorterPrefixes() {
        val history = listOf("X", "XZ", "XZJ", "其他片")
        // X / XZ 被清掉；XZJ 本身保留（等长不算前缀），随后由 addSearchHistory 去重置顶
        assertEquals(listOf("XZJ", "其他片"), removePrefixesOf(history, "XZJ"))
    }

    @Test
    fun removePrefixesOfKeepsLongerAndUnrelated() {
        // 反向不成立：写 "XZ" 不该删掉更长的 "XZJ"（那是用户更早搜过的另一个词）
        val history = listOf("XZJ", "其他片")
        assertEquals(listOf("XZJ", "其他片"), removePrefixesOf(history, "XZ"))
    }

    @Test
    fun removePrefixesOfIgnoresBlank() {
        val history = listOf("A")
        assertEquals(history, removePrefixesOf(history, "   "))
    }
}
