package com.jerocine.shell.data

import com.jerocine.shell.platform.KeyValueStore
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

/**
 * 登录 token 本地持久化。
 * 加密/明文回退的**创建逻辑已移入 platform 包**（EncryptedPrefsFactory.create，
 * 逻辑与改造前逐行等价）；本类只收 KeyValueStore，不持有 Context（R4/R5）。
 */
class TokenStore(private val store: KeyValueStore) {

    var token: String?
        get() = store.getString(KEY_TOKEN, null)
        set(v) { store.putString(KEY_TOKEN, v) }

    var userName: String?
        get() = store.getString(KEY_USER, null)
        set(v) { store.putString(KEY_USER, v) }

    /** 站点地址（web 壳加载页；接口域 2026-10-29 起由构建注入, 不再跟这里走） */
    var server: String?
        get() = store.getString(KEY_SERVER, null)
        set(v) { store.putString(KEY_SERVER, v) }

    /** 还原动画（老设备去抖动）：on / off / auto */
    var reduceMotion: String
        get() = store.getString(KEY_REDUCE_MOTION, "auto") ?: "auto"
        set(v) { store.putString(KEY_REDUCE_MOTION, v) }

    fun localHistories(): List<LocalHistoryRecord> {
        val raw = store.getString(KEY_LOCAL_HISTORY, null) ?: return emptyList()
        return runCatching {
            ApiClient.json.decodeFromString(ListSerializer(LocalHistoryRecord.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    fun upsertLocalHistory(record: LocalHistoryRecord, limit: Int = LOCAL_HISTORY_LIMIT) {
        val next = upsertLocalHistory(localHistories(), record, limit)
        saveLocalHistories(next)
    }

    fun updateLocalHistory(
        mid: Long,
        source: String,
        episodeIndex: Int,
        progress: Double,
        duration: Double,
        epid: String = "",
    ) {
        val existing = localHistories().firstOrNull { it.mid == mid } ?: return
        upsertLocalHistory(
            existing.copy(
                source = source.ifBlank { existing.source },
                episodeIndex = episodeIndex,
                progress = progress,
                duration = duration,
                // P0-3c（与 web 同口径）：**切集时清空 epid** —— 此处只有集下标、拿不到集名无法重算，
                // 留上一集的 epid 会让续播按它定位到**上一集**；清空后走"未命中回退 episodeIndex"。
                epid = if (episodeIndex == existing.episodeIndex) {
                    epid.ifBlank { existing.epid }
                } else {
                    ""
                },
                updatedAt = System.currentTimeMillis(),
            )
        )
    }

    fun deleteLocalHistory(mid: Long): Boolean {
        val current = localHistories()
        val next = current.filterNot { it.mid == mid }
        saveLocalHistories(next)
        return next.size != current.size
    }

    fun clearLocalHistory(): Boolean {
        val hadItems = localHistories().isNotEmpty()
        saveLocalHistories(emptyList())
        return hadItems
    }

    fun localFavorites(): List<LocalFavoriteRecord> {
        val raw = store.getString(KEY_LOCAL_FAVORITES, null) ?: return emptyList()
        return runCatching {
            ApiClient.json.decodeFromString(ListSerializer(LocalFavoriteRecord.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    fun isLocalFavorite(mid: Long): Boolean =
        localFavorites().any { it.mid == mid }

    fun toggleLocalFavorite(record: LocalFavoriteRecord): Boolean {
        val (next, selected) = toggleLocalFavorite(localFavorites(), record, LOCAL_FAVORITES_LIMIT)
        saveLocalFavorites(next)
        return selected
    }

    fun deleteLocalFavorite(mid: Long): Boolean {
        val current = localFavorites()
        val next = current.filterNot { it.mid == mid }
        saveLocalFavorites(next)
        return next.size != current.size
    }

    fun localSkipSettings(): List<SkipSetting> {
        val raw = store.getString(KEY_LOCAL_SKIP_SETTINGS, null) ?: return emptyList()
        return runCatching {
            ApiClient.json.decodeFromString(ListSerializer(SkipSetting.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    fun localSkipFor(mid: Long): SkipSetting? =
        localSkipSettings().firstOrNull { it.mid == mid }

    fun saveLocalSkipSetting(mid: Long, intro: Int, outro: Int) {
        val next = upsertLocalSkipSetting(
            localSkipSettings(),
            SkipSetting(mid = mid, intro = intro, outro = outro)
        )
        saveLocalSkipSettings(next)
    }

    fun searchHistory(): List<String> {
        val raw = store.getString(KEY_SEARCH_HISTORY, null) ?: return emptyList()
        return runCatching {
            ApiClient.json.decodeFromString(ListSerializer(String.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    fun addSearchHistory(keyword: String) {
        saveSearchHistory(addSearchHistory(searchHistory(), keyword, SEARCH_HISTORY_LIMIT))
    }

    fun removeSearchHistory(keyword: String): Boolean {
        val current = searchHistory()
        val next = removeSearchHistory(current, keyword)
        saveSearchHistory(next)
        return next.size != current.size
    }

    fun clearSearchHistory(): Boolean {
        val hadItems = searchHistory().isNotEmpty()
        saveSearchHistory(emptyList())
        return hadItems
    }

    /** 只清 token（换服务器/退出登录时保留 server 配置） */
    fun clear() { store.remove(KEY_TOKEN); store.remove(KEY_USER) }

    private fun saveLocalHistories(records: List<LocalHistoryRecord>) {
        val encoded = ApiClient.json.encodeToString(ListSerializer(LocalHistoryRecord.serializer()), records)
        store.putString(KEY_LOCAL_HISTORY, encoded)
    }

    private fun saveLocalFavorites(records: List<LocalFavoriteRecord>) {
        val encoded = ApiClient.json.encodeToString(ListSerializer(LocalFavoriteRecord.serializer()), records)
        store.putString(KEY_LOCAL_FAVORITES, encoded)
    }

    private fun saveLocalSkipSettings(settings: List<SkipSetting>) {
        val encoded = ApiClient.json.encodeToString(ListSerializer(SkipSetting.serializer()), settings)
        store.putString(KEY_LOCAL_SKIP_SETTINGS, encoded)
    }

    private fun saveSearchHistory(history: List<String>) {
        val encoded = ApiClient.json.encodeToString(ListSerializer(String.serializer()), history)
        store.putString(KEY_SEARCH_HISTORY, encoded)
    }

    companion object {
        private const val KEY_TOKEN = "token"
        private const val KEY_USER = "userName"
        private const val KEY_SERVER = "server"
        private const val KEY_REDUCE_MOTION = "reduce_motion"
        private const val KEY_LOCAL_HISTORY = "local_history"
        private const val KEY_LOCAL_FAVORITES = "local_favorites"
        private const val KEY_LOCAL_SKIP_SETTINGS = "local_skip_settings"
        private const val KEY_SEARCH_HISTORY = "search_history"
        private const val LOCAL_HISTORY_LIMIT = 60
        private const val LOCAL_FAVORITES_LIMIT = 60
        private const val SEARCH_HISTORY_LIMIT = 10
    }
}
