package com.jerocine.shell.vm

import com.jerocine.shell.data.Card
import com.jerocine.shell.data.ServiceLocator

private const val HOME_PANEL_SIZE = 3

data class HomeTvPanel(
    val id: Long,
    val title: String,
    val subtitle: String,
    val items: List<Card>,
)

data class HomeTvDashboardModel(
    /** 兼容位：= heroes.firstOrNull()（单张展示的地方不用改） */
    val hero: Card?,
    /** hero 轮播列表：最多 5 张，由 HeroItems 规则派生（banners 优先、hot→latest、按 mid 去重） */
    val heroes: List<Card>,
    val hotPanel: List<Card>,
    val latestPanel: List<Card>,
    val categoryPanels: List<HomeTvPanel>,
    val firstPid: Long,
)

fun deriveHomeTvDashboard(input: HomeDashboard): HomeTvDashboardModel {
    val rows = input.home.rows
    // 派生规则只在 HeroItems 一处（M6 Task 31 第三轮）：这里不再自己挑第一张
    // 后台轮播位优先（2026-12-13 用户第 4 条）：web 端是「轮播位优先、空了回退影片派生」，
    // 安卓此前把 banners 写死成 null，所以 hero 内容一直和 web 对不上。
    val bannerCards = input.banners.map { it.toCard(ServiceLocator.serverBase) }
    val heroes = HeroItems.derive(banners = bannerCards, rows = rows).mapNotNull { item ->
        (item.target as? HeroTarget.Film)?.let { film ->
            // 先从轮播位取（自定义位可能不在 rows 里），再回退 rows
            bannerCards.firstOrNull { it.mid == film.mid }
                ?: rows.asSequence().flatMap { it.hot + it.latest }.firstOrNull { it.mid == film.mid }
        }
    }
    val hero = heroes.firstOrNull()
    val hotPanel = rows.asSequence()
        .flatMap { it.hot.asSequence() }
        .distinctBy { it.mid }
        .take(HOME_PANEL_SIZE)
        .toList()
    val hotIds = hotPanel.map { it.mid }.toSet()
    val latestPanel = rows.asSequence()
        .flatMap { it.latest.asSequence() }
        .distinctBy { it.mid }
        .filterNot { it.mid in hotIds }
        .take(HOME_PANEL_SIZE)
        .toList()
    val categoryPanels = rows.mapNotNull { row ->
        val items = (if (row.hot.isNotEmpty()) row.hot else row.latest)
            .distinctBy { it.mid }
            .take(HOME_PANEL_SIZE)
        if (items.isEmpty()) null else HomeTvPanel(
            id = row.nav.id,
            title = row.nav.name.ifBlank { "推荐" },
            subtitle = categorySubtitle(row.nav.name),
            items = items,
        )
    }
    val firstPid = rows.firstOrNull { it.nav.pid == 0L }?.nav?.id
        ?: rows.firstOrNull()?.nav?.pid
        ?: 0L
    return HomeTvDashboardModel(hero, heroes, hotPanel, latestPanel, categoryPanels, firstPid)
}

private fun categorySubtitle(name: String): String = when (name) {
    "电视剧" -> "热播好剧抢先看"
    "电影" -> "院线大片合集"
    "综艺" -> "爆笑解压"
    "动漫", "动画" -> "国漫日番"
    "纪录片" -> "真实之美"
    "少儿" -> "放心看"
    "短剧" -> "高能反转"
    else -> "精彩内容随心看"
}
