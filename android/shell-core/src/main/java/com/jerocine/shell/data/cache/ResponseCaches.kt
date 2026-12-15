package com.jerocine.shell.data.cache

import com.jerocine.shell.data.Card
import com.jerocine.shell.data.ClassifyResp
import com.jerocine.shell.data.FilmDetailResp
import com.jerocine.shell.data.FilmFilters
import com.jerocine.shell.data.HomeResp
import com.jerocine.shell.data.NavCategory

/**
 * 仓储层缓存集合（M5 Task 27）。做成类而非单例：单测可各建一份互不干扰；
 * 生产由 `FilmRepository` 的默认参数持有一份。
 *
 * **注意：`films/{mid}/play` 不进任何缓存**（播放地址带签名且有时效，3 小时级）。
 */
class ResponseCaches {
    val home = ResponseCache<HomeResp>(CachePolicy.HOME_TTL_MS)
    val categories = ResponseCache<List<NavCategory>>(CachePolicy.HOME_TTL_MS)
    /** 后台轮播位：与 home 同 TTL（都是首页首屏数据，后台改完最迟一轮刷新生效） */
    val banners = ResponseCache<List<com.jerocine.shell.data.BannerItem>>(CachePolicy.HOME_TTL_MS)
    val filters = ResponseCache<FilmFilters>(CachePolicy.HOME_TTL_MS)
    val classify = ResponseCache<ClassifyResp>(CachePolicy.HOME_TTL_MS)
    val detail = ResponseCache<FilmDetailResp>(CachePolicy.DETAIL_TTL_MS)

    /**
     * 详情页的「主信息」（不含推荐）。
     *
     * 与 [detail] 分开存：详情页现在两步取 —— 先 `films/{mid}?related=0` 立即渲染主信息，
     * 再单独拉推荐。若共用一个缓存条目，先到的「无推荐」版本会把带推荐的版本覆盖掉，
     * 别的调用方（web 契约路径）拿到的推荐就凭空消失了。
     */
    val detailMain = ResponseCache<FilmDetailResp>(CachePolicy.DETAIL_TTL_MS)

    /** 相关推荐（独立缓存，与主信息解耦） */
    val related = ResponseCache<List<Card>>(CachePolicy.DETAIL_TTL_MS)
    val filmsList = ResponseCache<com.jerocine.shell.data.CardPage>(CachePolicy.LIST_TTL_MS)
    val userHistory = ResponseCache<List<com.jerocine.shell.data.HistoryItem>>(CachePolicy.USER_TTL_MS)
    val userFavorites = ResponseCache<List<com.jerocine.shell.data.FavoriteItem>>(CachePolicy.USER_TTL_MS)
    val liveChannels = ResponseCache<List<com.jerocine.shell.data.LiveChannel>>(CachePolicy.LIVE_CHANNEL_TTL_MS)

    /** 所有缓存当前条目数之和（反向断言用：play 调用后必须为 0）。 */
    fun totalEntries(): Int =
        home.size() + categories.size() + banners.size() + filters.size() + classify.size() + detail.size() +
            filmsList.size() + userHistory.size() + userFavorites.size() + liveChannels.size()

    fun clearAll() {
        home.clear(); categories.clear(); banners.clear(); filters.clear(); classify.clear(); detail.clear()
        filmsList.clear(); userHistory.clear(); userFavorites.clear(); liveChannels.clear()
    }
}
