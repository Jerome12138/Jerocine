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
    fun limitsCategorySectionsForLowEndHome() {
        val rows = (1L..7L).map { id ->
            row(id, "分类$id", cards(id * 100, 3), cards(10_000 + id * 100, 3))
        }

        val sections = mapHomeSections(HomeDashboard(home = HomeResp(rows = rows)))

        val panels = sections.flatMap { listOfNotNull(it.left, it.right) }
        assertEquals(3, sections.size)
        assertEquals(4, panels.count { it.stableKey.startsWith("category:") })
    }

    @Test
    fun mapsAtMostFourTopLevelNavigationItems() {
        val dashboard = HomeDashboard(
            home = HomeResp(
                rows = (1L..6L).map { id ->
                    row(id, "分类$id", cards(id * 10, 6), emptyList())
                },
            ),
        )

        // 顶栏导航结构（2026-12-12 起）：首项「首页」 + 最多 4 个一级分类 + 末项「热榜」。
        // 「直播」已改为金刚区卡片，不再占导航位。
        val nav = mapHomeNavigation(dashboard)
        assertEquals(
            listOf(HomeNavTarget.HOME, HomeNavTarget.CATEGORY, HomeNavTarget.CATEGORY,
                HomeNavTarget.CATEGORY, HomeNavTarget.CATEGORY, HomeNavTarget.HOT_BOARD),
            nav.map { it.target },
        )
        // 中间四项才是一级分类，必须是真实 id（> 0）；首尾两项是占位 id
        assertEquals(listOf(1L, 2L, 3L, 4L), nav.filter { it.target == HomeNavTarget.CATEGORY }.map { it.id })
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
