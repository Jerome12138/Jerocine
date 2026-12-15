package com.jerocine.shell.data.cache

/**
 * 缓存 key 的**唯一拼装处**（M5 Task 27）。
 *
 * 规则：
 * - 列表/检索 key 必须含**全部查询条件与分页**，否则翻页会命中上一页结果；
 * - 用户私有数据的 key 必须含**用户维度**（[userKey]），未登录用 "anon"，绝不允许跨用户命中；
 * - 「刚写就读」的接口（如 isFavorite）不缓存，故这里不提供对应 key。
 */
object CacheKeys {

    fun films(
        keyword: String?, pid: Long?, category: Long?, plot: String?,
        area: String?, language: String?, year: Int?, sort: String?,
        current: Int, size: Int,
    ): String = "films|" + (keyword ?: "") + "|" + (pid ?: "") + "|" + (category ?: "") + "|" +
        (plot ?: "") + "|" + (area ?: "") + "|" + (language ?: "") + "|" + (year ?: "") + "|" +
        (sort ?: "") + "|" + current + "|" + size

    fun userHistory(userKey: String, page: Int, size: Int): String = "hist|$userKey|$page|$size"

    fun userFavorites(userKey: String, page: Int, size: Int): String = "fav|$userKey|$page|$size"

    fun liveChannels(sourceId: Long): String = "liveCh|$sourceId"

    fun liveEpg(sourceId: Long): String = "liveEpg|$sourceId"
}
