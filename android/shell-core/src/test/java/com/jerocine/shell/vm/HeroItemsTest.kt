package com.jerocine.shell.vm

import com.jerocine.shell.data.Card
import com.jerocine.shell.data.HomeRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** hero 派生与 link 判定（M6 Task 31 第二轮）。 */
class HeroItemsTest {

    private fun card(mid: Long, name: String) = Card(mid = mid, name = name, cover = "http://c/$mid.jpg")

    @Test
    fun `banners 非空时不走首页派生`() {
        val banners = listOf(card(1, "运营A"), card(2, "运营B"))
        val rows = listOf(HomeRow(hot = listOf(card(9, "首页热"))))
        val items = HeroItems.derive(banners, rows)
        // 两路混排会让排序不可解释：结果必须完全是 banners
        assertEquals(listOf("运营A", "运营B"), items.map { it.title })
    }

    @Test
    fun `banners 为空时回退首页派生，hot 优先 latest 兜底`() {
        val rows = listOf(
            HomeRow(latest = listOf(card(11, "只有latest"))),
            HomeRow(hot = listOf(card(12, "有hot")), latest = listOf(card(13, "hot优先忽略我"))),
        )
        val items = HeroItems.derive(emptyList(), rows)
        assertEquals(listOf("只有latest", "有hot"), items.map { it.title })
    }

    @Test
    fun `去重按 mid，上限 5`() {
        val dup = listOf(card(1, "A"), card(1, "A重复"), card(2, "B"), card(3, "C"), card(4, "D"), card(5, "E"), card(6, "F"))
        val items = HeroItems.derive(dup, emptyList())
        assertEquals(5, items.size)
        assertEquals(listOf("A", "B", "C", "D", "E"), items.map { it.title })
    }

    @Test
    fun `link 三类判定`() {
        assertEquals(HeroTarget.Film(7), HeroItems.classifyLink("/movie/7"))
        assertEquals(HeroTarget.Film(8), HeroItems.classifyLink("https://x.test/detail/8?from=hero"))
        assertEquals(HeroTarget.Film(9), HeroItems.classifyLink("/play?mid=9"))
        assertTrue(HeroItems.classifyLink("https://other.test/promo") is HeroTarget.External)
    }

    @Test
    fun `本站域名但解析不出 mid 时按站外处理`() {
        // 取舍：不猜 mid → 不跳错详情页；也不丢弃 → 用户仍能打开页面看到内容
        val r = HeroItems.classifyLink("https://our.test/special/activity", ourHost = "our.test")
        assertTrue(r is HeroTarget.External)
    }

    @Test
    fun `非 http 且无 mid 时按无目标处理`() {
        assertEquals(HeroTarget.None, HeroItems.classifyLink("  "))
        assertEquals(HeroTarget.None, HeroItems.classifyLink("javascript:void(0)"))
    }
}
