package com.jerocine.shell.data

import com.jerocine.shell.data.cache.CacheKeys
import com.jerocine.shell.data.cache.ResponseCaches

/**
 * 用户数据仓库：历史 / 收藏 / 跳过设置。均需登录（Bearer）。
 * 上报失败不影响播放，调用方 fire-and-forget。
 */
class UserRepository(
    private val api: UserApi,
    private val caches: ResponseCaches = ResponseCaches(),
    private val userKey: () -> String = { "anon" },
) {

    suspend fun me(): MeResp? = runCatching { api.me() }.getOrNull()

    suspend fun upsertHistory(req: HistoryReq): Boolean {
        val ok = runCatching { api.upsertHistory(req); true }.getOrDefault(false)
        // 写后立即失效：不能只靠 TTL，否则用户刚操作完回列表看不到变化
        if (ok) caches.userHistory.clear()
        return ok
    }

    suspend fun historyList(page: Int = 1, size: Int = 30): List<HistoryItem> =
        cachedValue(caches.userHistory, CacheKeys.userHistory(userKey(), page, size)) {
            runCatching { api.historyList(page, size).list }.getOrDefault(emptyList())
        }

    suspend fun historyDelete(mid: Long): Boolean {
        val ok = runCatching { api.historyDelete(mid); true }.getOrDefault(false)
        if (ok) caches.userHistory.clear()
        return ok
    }

    suspend fun historyClear(): Boolean {
        val ok = runCatching { api.historyClear(); true }.getOrDefault(false)
        if (ok) caches.userHistory.clear()
        return ok
    }

    suspend fun addFavorite(mid: Long): Boolean {
        val ok = runCatching { api.addFavorite(FavoriteReq(mid)); true }.getOrDefault(false)
        // 写后立即失效（收藏列表 key 含用户维度，clear() 不会跨用户误伤）
        if (ok) caches.userFavorites.clear()
        return ok
    }

    suspend fun favoriteList(page: Int = 1, size: Int = 30): List<FavoriteItem> =
        cachedValue(caches.userFavorites, CacheKeys.userFavorites(userKey(), page, size)) {
            runCatching { api.favoriteList(page, size).list }.getOrDefault(emptyList())
        }

    suspend fun favoriteRemove(mid: Long): Boolean {
        val ok = runCatching { api.favoriteRemove(mid); true }.getOrDefault(false)
        if (ok) caches.userFavorites.clear()
        return ok
    }

    suspend fun isFavorite(mid: Long): Boolean =
        runCatching { api.checkFavorite(mid).values.firstOrNull() == true }.getOrDefault(false)

    suspend fun toggleFavorite(mid: Long): Boolean {
        return if (isFavorite(mid)) {
            runCatching { api.favoriteRemove(mid); false }.getOrDefault(true)
        } else {
            runCatching { api.addFavorite(FavoriteReq(mid)); true }.getOrDefault(false)
        }
    }

    /**
     * 取某部片的账号级跳过配置：登录且服务端有该 mid 记录才返回，否则 null。
     * 默认值（连续剧 90/60）由播放层按「是否多集」决定——电影不应默认跳过片头。
     */
    suspend fun skipFor(mid: Long): SkipSetting? {
        if (!ServiceLocator.isLoggedIn) return null
        val list = runCatching { api.skipSettings() }.getOrDefault(emptyList())
        return list.firstOrNull { it.mid == mid }
    }

    suspend fun saveSkipSetting(mid: Long, intro: Int, outro: Int): Boolean =
        runCatching {
            api.skipSave(
                mid,
                SkipReq(
                    intro = intro.coerceAtLeast(0),
                    outro = outro.coerceAtLeast(0),
                )
            )
            true
        }.getOrDefault(false)
}
