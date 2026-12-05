package com.jerocine.shell.data

import com.jerocine.shell.data.cache.CacheKeys
import com.jerocine.shell.data.cache.ResponseCache
import com.jerocine.shell.data.cache.ResponseCaches
import retrofit2.HttpException

/** 业务异常：从 RFC7807 problem+json 提取 message */
class ApiException(val status: Int, message: String) : Exception(message)

internal inline fun <T> call(block: () -> T): T = try {
    block()
} catch (e: HttpException) {
    val msg = runCatching {
        val body = e.response()?.errorBody()?.string().orEmpty()
        ApiClient.json.decodeFromString(Problem.serializer(), body).message
    }.getOrNull()
    throw ApiException(e.code(), msg?.ifBlank { null } ?: "请求失败(${e.code()})")
}

/** 影视数据仓库：/api/v1 无信封，直接返回；错误转 ApiException */
class FilmRepository(
    private val api: JerocineApi,
    private val caches: ResponseCaches = ResponseCaches(),
) {

    suspend fun home(): HomeResp = cachedValue(caches.home, "home") { call { api.home() } }

    suspend fun categories(): List<NavCategory> =
        cachedValue(caches.categories, "categories") { call { api.categories() } }

    suspend fun films(
        keyword: String? = null,
        pid: Long? = null,
        category: Long? = null,
        plot: String? = null,
        area: String? = null,
        language: String? = null,
        year: Int? = null,
        sort: String? = null,
        current: Int = 1,
        size: Int = 30,
    ): CardPage = cachedValue(
        caches.filmsList,
        CacheKeys.films(keyword, pid, category, plot, area, language, year, sort, current, size),
    ) {
        call {
            api.films(
            keyword = keyword,
            pid = pid,
            category = category,
            plot = plot,
            area = area,
            language = language,
            year = year,
            sort = sort,
            current = current,
            size = size,
        )
        }
    }

    suspend fun filters(pid: Long): FilmFilters =
        cachedValue(caches.filters, "filters:$pid") { call { api.filters(pid) } }

    suspend fun classify(pid: Long): ClassifyResp =
        cachedValue(caches.classify, "classify:$pid") { call { api.classify(pid) } }

    suspend fun filmDetail(mid: Long): FilmDetailResp =
        cachedValue(caches.detail, "detail:$mid") { call { api.filmDetail(mid) } }

    /**
     * 陈旧则先返回旧值并在后台刷新；新鲜直接返回；未命中才走 loader。
     * `playInfo` 故意**不走**这里（签名地址有时效，缓存即失效）。
     */

    suspend fun playInfo(mid: Long, source: String? = null, episode: Int = 0): PlayInfoResp =
        call { api.playInfo(mid, source, episode) }

    // 设备码登录
    suspend fun deviceCode(): DeviceCodeResp = call { api.deviceCode() }
    suspend fun devicePoll(deviceCode: String): DevicePollResp =
        call { api.devicePoll(mapOf("deviceCode" to deviceCode)) }
    suspend fun login(account: String, password: String): LoginResp =
        call { api.login(LoginReq(account = account, password = password)) }
    /** 原始 JSON 转发（M4 Task 24：策略字段需原样解析）。 */
    suspend fun latestVersionRaw(channel: Int = 0): String = api.latestVersionRaw(channel)

    suspend fun latestVersion(channel: Int = 0): AppVersion =
        call { api.latestVersion(channel) }
}

/** 陈旧先返回旧值并后台刷新；新鲜直接返回；未命中走 loader。playInfo 不适用（签名地址有时效）。 */
internal suspend fun <T> cachedValue(cache: ResponseCache<T>, key: String, loader: suspend () -> T): T {
    val snap = cache.get(key)
    if (snap != null) {
        if (!snap.fresh) {
            Thread { kotlinx.coroutines.runBlocking { runCatching { cache.put(key, loader()) } } }.start()
        }
        return snap.value
    }
    val v = loader()
    cache.put(key, v)
    return v
}
