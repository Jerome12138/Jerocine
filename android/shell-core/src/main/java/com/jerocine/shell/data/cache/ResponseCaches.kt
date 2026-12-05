package com.jerocine.shell.data.cache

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
    val filters = ResponseCache<FilmFilters>(CachePolicy.HOME_TTL_MS)
    val classify = ResponseCache<ClassifyResp>(CachePolicy.HOME_TTL_MS)
    val detail = ResponseCache<FilmDetailResp>(CachePolicy.DETAIL_TTL_MS)

    /** 所有缓存当前条目数之和（反向断言用：play 调用后必须为 0）。 */
    fun totalEntries(): Int =
        home.size() + categories.size() + filters.size() + classify.size() + detail.size()

    fun clearAll() {
        home.clear(); categories.clear(); filters.clear(); classify.clear(); detail.clear()
    }
}
