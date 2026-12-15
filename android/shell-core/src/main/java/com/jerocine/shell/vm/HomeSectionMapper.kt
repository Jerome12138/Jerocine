package com.jerocine.shell.vm

import com.jerocine.shell.data.Card
import com.jerocine.shell.data.HomeRow
import com.jerocine.shell.data.NavCategory

data class HomeSectionItem(
    val stableKey: String,
    val title: String,
    val subtitle: String,
    val items: List<Card>,
    val categoryId: Long? = null,
    /** 是否「热门榜单」面板：真时标题行右侧出现「更多」→ 进热榜页（M6 Task 35） */
    val isHotBoard: Boolean = false,
    val tone: HomePanelTone = HomePanelTone.CYAN,
)

enum class HomePanelTone { CYAN, AMBER, PURPLE }

data class HomeSectionPair(
    val left: HomeSectionItem,
    val right: HomeSectionItem?,
)

/**
 * 导航条项的目标：回首页顶部 / 分类页 / 热榜页
 * （M6 Task 35 —— 不能拿 id 复用，语义会串）
 */
enum class HomeNavTarget { HOME, CATEGORY, HOT_BOARD }

data class HomeNavItem(
    val id: Long,
    val title: String,
    val target: HomeNavTarget = HomeNavTarget.CATEGORY,
)

/**
 * 导航条首项「首页」：2026-12-12 用户要求补上（此前胶囊里没有回首页的入口）。
 * id 用 -1 占位，跳转靠 target。
 */
private val HOME_NAV = listOf(HomeNavItem(id = -1L, title = "首页", target = HomeNavTarget.HOME))

/** 导航条末尾固定的「热榜」项（规格 §5.12）。id 用 0 占位——跳转靠 target，不靠 id */
private val HOT_BOARD_NAV = listOf(HomeNavItem(id = 0L, title = "热榜", target = HomeNavTarget.HOT_BOARD))

/**
 * 从**分类表**构造顶栏导航（2026-12-13）。
 *
 * 为什么要单独抽出来：分类页 / 热榜页现在也用同一条顶部导航栏（用户要求与首页一致），
 * 但那两个页面手上没有 [HomeDashboard]（只有 pid）。把「分类表 → 导航项」这段逻辑
 * 独立出来，三处共用同一口径：首页 = 首页 + **全部**一级分类 + 热榜。
 */
fun mapHomeNavigationFromCategories(
    categories: List<NavCategory>,
    rows: List<HomeRow> = emptyList(),
): List<HomeNavItem> {
    val fromCategories = categories
        .asSequence()
        .filter { it.pid == 0L }          // 只要一级（二级是子分类，不进顶栏）
        // 000037: show=顶栏导航显示(仅一级有意义; 旧 server 不返回时 show=true 默认 true 兼容)
        .filter { it.show }
        .map { HomeNavItem(it.id, it.name.ifBlank { "分类" }) }
        .distinctBy(HomeNavItem::id)
        // 原来 take(4)：线上有 7 条一级分类（电影片/连续剧/综艺片/动漫片/短剧/AI漫剧…），
        // 后面几个既进不了导航、也就永远点不到。用户 2026-12-14 要求全部放开。
        .toList()
    if (fromCategories.isNotEmpty()) return HOME_NAV + fromCategories + HOT_BOARD_NAV
    // 兼容：极老接口只返回 rows[].nav
    return HOME_NAV + rows
        .asSequence()
        .filter { it.nav.show }
        .map { HomeNavItem(it.nav.id, it.nav.name.ifBlank { "分类" }) }
        .distinctBy(HomeNavItem::id)
        .toList() + HOT_BOARD_NAV
}

fun mapHomeNavigation(dashboard: HomeDashboard): List<HomeNavItem> =
    mapHomeNavigationFromCategories(dashboard.home.categories, dashboard.home.rows)


fun mapHomeSections(dashboard: HomeDashboard): List<HomeSectionPair> {
    val model = deriveHomeTvDashboard(dashboard)
    val panels = buildList {
        if (model.hotPanel.isNotEmpty()) {
            add(HomeSectionItem("hot", "热门榜单", "最热抢先看", model.hotPanel, isHotBoard = true))
        }
        if (model.latestPanel.isNotEmpty()) {
            add(
                HomeSectionItem(
                    "latest",
                    "最新上架",
                    "每日更新",
                    model.latestPanel,
                    tone = HomePanelTone.AMBER,
                ),
            )
        }
        // 按接口返回多少就显示多少（2026-12-13 用户第 7 条）。
        // 原先 take(4)：线上 rows 有 7 条（电影片/连续剧/综艺片/动漫片/演员/短剧/AI漫剧），
        // 后 3 个分类的面板整块消失，用户看到的就是「首页卡片被写死了」。web 端不限制数量。
        model.categoryPanels.forEachIndexed { index, panel ->
            add(
                HomeSectionItem(
                    stableKey = "category:${panel.id}",
                    title = panel.title,
                    subtitle = panel.subtitle,
                    items = panel.items,
                    categoryId = panel.id,
                    tone = if (index % 2 == 0) HomePanelTone.CYAN else HomePanelTone.PURPLE,
                ),
            )
        }
    }
    return panels.chunked(2).map { pair -> HomeSectionPair(pair[0], pair.getOrNull(1)) }
}
