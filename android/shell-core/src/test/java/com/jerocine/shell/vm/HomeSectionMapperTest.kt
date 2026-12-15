package com.jerocine.shell.vm

import com.jerocine.shell.data.Card
import com.jerocine.shell.vm.mapHomeSections
import com.jerocine.shell.vm.mapHomeNavigation
import com.jerocine.shell.vm.HomePanelTone
import com.jerocine.shell.data.HomeResp
import com.jerocine.shell.data.HomeRow
import com.jerocine.shell.data.NavCategory
import com.jerocine.shell.vm.HomeDashboard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeSectionMapperTest {
    @Test
    fun mapsBoundedSectionsWithStableKeys() {
        val dashboard = HomeDashboard(
            home = HomeResp(
                rows = listOf(
                    row(7, "电影", cards(100, 7), cards(200, 7)),
                    row(9, "电视剧", cards(300, 7), cards(400, 7)),
                ),
            ),
        )

        val sections = mapHomeSections(dashboard)

        val panels = sections.flatMap { listOfNotNull(it.left, it.right) }
        assertEquals(listOf("hot", "latest", "category:7", "category:9"), panels.map { it.stableKey })
        assertTrue(panels.all { it.items.size == 3 })
        assertEquals("热门榜单", sections.first().left.title)
        assertEquals("最新上架", sections.first().right?.title)
        assertEquals(HomePanelTone.CYAN, panels[0].tone)
        assertEquals(HomePanelTone.AMBER, panels[1].tone)
        assertEquals(HomePanelTone.CYAN, panels[2].tone)
        assertEquals(HomePanelTone.PURPLE, panels[3].tone)
    }

    @Test
    /**
     * 分类面板**不设上限**（2026-12-13 用户第 7 条）。
     *
     * 原先 `take(4)`：线上 rows 有 7 条（电影片/连续剧/综艺片/动漫片/演员/短剧/AI漫剧），
     * 后 3 个分类的面板整块消失 —— 用户看到的就是「首页卡片被写死了」。
     * web 端不限制数量，这里改成同样的口径：接口返回多少就展示多少。
     */
    fun showsAllCategorySections() {
        val rows = (1L..7L).map { id ->
            row(id, "分类$id", cards(id * 100, 3), cards(10_000 + id * 100, 3))
        }

        val sections = mapHomeSections(HomeDashboard(home = HomeResp(rows = rows)))

        val panels = sections.flatMap { listOfNotNull(it.left, it.right) }
        // 7 个分类全部出现（另有 hot/latest 两块，所以 panels 数 = 7 + 2）
        assertEquals(7, panels.count { it.stableKey.startsWith("category:") })
        // 两块一行 → 7 个分类面板占 4 行（最后一对只有一个）
        assertEquals(5, sections.size)
    }

    @Test
    fun mapsAllTopLevelNavigationItems() {
        val dashboard = HomeDashboard(
            home = HomeResp(
                rows = (1L..6L).map { id ->
                    row(id, "分类$id", cards(id * 10, 6), emptyList())
                },
            ),
        )

        // 顶栏导航结构（2026-12-14 起）：首项「首页」 + **全部**一级分类 + 末项「热榜」。
        // 原先是「最多 4 个」：线上有 7 条一级分类，后面几个永远点不到（用户要求全部放开）。
        // 「直播」已改为金刚区卡片，不再占导航位。
        val nav = mapHomeNavigation(dashboard)
        assertEquals(
            listOf(
                HomeNavTarget.HOME,
                HomeNavTarget.CATEGORY, HomeNavTarget.CATEGORY, HomeNavTarget.CATEGORY,
                HomeNavTarget.CATEGORY, HomeNavTarget.CATEGORY, HomeNavTarget.CATEGORY,
                HomeNavTarget.HOT_BOARD,
            ),
            nav.map { it.target },
        )
        // 中间六项是一级分类，必须是真实 id（> 0）；首尾两项是占位 id
        assertEquals(
            listOf(1L, 2L, 3L, 4L, 5L, 6L),
            nav.filter { it.target == HomeNavTarget.CATEGORY }.map { it.id },
        )
        assertTrue("首页/热榜项 id 是占位，不得为正", nav.first().id < 0 && nav.last().id == 0L)
    }
    // 000037: show=false 的分类不出现在顶栏导航(旧 server 默认 true, 兼容).
    @Test
    fun filtersHiddenNavCategories() {
        val dashboard = HomeDashboard(
            home = HomeResp(
                rows = listOf(
                    row(1, "电影", cards(10, 3), cards(20, 3)),
                    row(2, "动漫", cards(30, 3), cards(40, 3)).copy(
                        nav = NavCategory(id = 2, pid = 0, name = "动漫", show = false)
                    ),
                    row(3, "综艺", cards(50, 3), cards(60, 3)),
                ),
            ),
        )

        // show=false 的分类不出现；首尾的「首页」「热榜」仍在
        assertEquals(
            listOf(1L, 3L),
            mapHomeNavigation(dashboard)
                .filter { it.target == HomeNavTarget.CATEGORY }
                .map { it.id },
        )
    }

    private fun row(id: Long, name: String, hot: List<Card>, latest: List<Card>) = HomeRow(
        nav = NavCategory(id = id, pid = 0, name = name),
        hot = hot,
        latest = latest,
    )

    private fun cards(start: Long, count: Int) =
        (0 until count).map { Card(mid = start + it, name = "影片${start + it}") }
}
