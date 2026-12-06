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

    /**
     * 清掉用户私有数据的缓存（历史 + 收藏）。
     *
     * 调用时机：**换账号 / 退出登录**。只靠 per-write 失效不够——那两个列表的缓存
     * 在「退出 → 另一个账号登录」之间没有任何写入动作去触发失效，会直接把上一个人的
     * 数据留给下一个人（见 [tokenKey] 注释里的完整路径）。
     */
    fun clearUserCache() {
        caches.userHistory.clear()
        caches.userFavorites.clear()
    }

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

    /**
     * 详情页「收藏/取消收藏」的一步式入口。
     *
     * **必须与 [addFavorite] / [favoriteRemove] 一样做写后失效**（复审补）：本方法原先
     * 直接调 `api` 而绕过了那两个包装方法，于是收藏成功但 `favoriteList` 的缓存还在，
     * 用户从详情页收藏 → 进收藏页看到的仍是旧列表（TTL 内且无任何提示），
     * 以为「收藏没生效」。这正是「缓存接上了、失效没接」的典型用户可见故障。
     *
     * @return 操作后的收藏态（失败时返回操作前的值，语义见各分支）
     */
    suspend fun toggleFavorite(mid: Long): Boolean {
        return if (isFavorite(mid)) {
            val ok = runCatching { api.favoriteRemove(mid) }.isSuccess
            if (ok) caches.userFavorites.clear()
            ok.not()  // 成功取消 → 未收藏(false)；失败 → 仍收藏(true)
        } else {
            val ok = runCatching { api.addFavorite(FavoriteReq(mid)) }.isSuccess
            if (ok) caches.userFavorites.clear()
            ok        // 成功收藏 → true；失败 → 仍未收藏(false)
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

    companion object {
        /**
         * 用户维度的缓存 key 分量 —— **必须由 token 派生，不能是常量**（M5 复审补）。
         *
         * 原先 `ServiceLocator` 用默认 `userKey = { "anon" }`，于是每个登录用户的
         * `hist|anon|1|30` / `fav|anon|1|30` 都是同一个 key。真实路径：
         * A 登录 → 读收藏（缓存 A 的数据）→ 退出（`logout()` 只清 token，缓存还在）
         * → B 登录（同一进程，不重启）→ 读收藏 → **命中 A 的缓存，看到 A 的收藏与观看历史**。
         * 这是隐私级串数据，且改造前没有缓存、不会发生。
         *
         * 取 SHA-256 前 16 位十六进制：同一 token 恒定（不抖动），换 token 必变
         * （重新登录换 key 只是多一次 miss，代价可接受）；比 `hashCode()` 更抗碰撞，
         * 不会出现「两个用户撞进同一个 key」。
         */
        fun tokenKey(token: String?): String {
            if (token.isNullOrBlank()) return "anon"
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
            val sb = StringBuilder(16)
            for (i in 0 until 8) {
                val b = digest[i].toInt() and 0xff
                sb.append(HEX[b ushr 4]).append(HEX[b and 0x0f])
            }
            return sb.toString()
        }

        private val HEX = "0123456789abcdef".toCharArray()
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
