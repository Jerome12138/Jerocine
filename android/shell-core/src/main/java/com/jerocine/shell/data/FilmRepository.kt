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

/** 首页落盘快照的有效期：一天。过期就正常等网络（避免长期显示陈旧榜单） */
const val HOME_SNAPSHOT_MAX_AGE_MS = 24L * 60 * 60 * 1000

/** 影视数据仓库：/api/v1 无信封，直接返回；错误转 ApiException */
class FilmRepository(
    private val api: JerocineApi,
    private val caches: ResponseCaches = ResponseCaches(),
) {

    /**
     * 清掉本仓库的内存缓存（2026-12-14 设置抽屉「刷新」用）。
     *
     * 为什么必须有：抽屉的刷新原先只是 detach/attach 重建视图，而 ViewModel 活着、
     * 缓存也在 TTL 内 → 数据原样返回，用户看到的就是「点了刷新没反应」。
     */
    fun clearCaches() = caches.clearAll()

    /**
     * 首页数据。成功时顺带把响应**落盘**（[ServiceLocator.homeSnapshot]），
     * 供下次冷启动先填满界面 —— 内存缓存进程一死就没了，冷启动必然要等网络。
     * 落盘失败不影响返回（runCatching）。
     */
    suspend fun home(): HomeResp {
        val resp = cachedValue(caches.home, "home") { call { api.home() } }
        runCatching {
            ServiceLocator.homeSnapshot?.save(ApiClient.json.encodeToString(HomeResp.serializer(), resp))
        }
        return resp
    }

    /**
     * 冷启动用：读上次首页快照。过期/没有/损坏都返回 null（调用方走正常加载态）。
     * 不抛异常 —— 缓存只是体验优化。
     */
    fun homeSnapshot(maxAgeMs: Long = HOME_SNAPSHOT_MAX_AGE_MS): HomeResp? = runCatching {
        val raw = ServiceLocator.homeSnapshot?.load(maxAgeMs) ?: return null
        ApiClient.json.decodeFromString(HomeResp.serializer(), raw)
    }.getOrNull()

    /**
     * 后台轮播位（2026-12-13）。hero 的**首选**数据源：
     * web 端是「轮播位优先、空了才回退影片派生」，安卓端此前把 banners 写死成 null，
     * 所以 hero 内容一直和 web 对不上（用户第 4 条）。
     */
    suspend fun banners(): List<BannerItem> =
        cachedValue(caches.banners, "banners") { call { api.banners() } }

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
     * 详情页的**主信息**（服务端跳过推荐计算）。
     *
     * 为什么单独一个方法：详情页要「主信息先出、推荐后补」（2026-12-15 用户反馈详情页慢）。
     * 服务端一次算详情 + 推荐时，冷缓存下接口耗时是两者之和；跳过推荐后主信息基本就是
     * 一次详情查询的时间。推荐由 [filmRelated] 补，两条缓存条目也分开（见 ResponseCaches）。
     */
    suspend fun filmDetailMain(mid: Long): FilmDetailResp =
        cachedValue(caches.detailMain, "detail-main:$mid") {
            call { api.filmDetail(mid, withRelated = false) }
        }

    /** 相关推荐（详情页第二步；独立缓存，失败不影响主信息）。 */
    suspend fun filmRelated(mid: Long): List<Card> =
        cachedValue(caches.related, "related:$mid") { call { api.filmRelated(mid) } }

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

    suspend fun latestVersion(channel: Int = 0): com.jerocine.shell.update.AppVersion =
        call { api.latestVersion(channel) }
}

/**
 * 陈旧刷新的执行器（M5 复审补）——原实现是「每次陈旧命中就 new 一个裸 Thread」：
 * 无池化、无上限、不可取消。慢网下翻几页就能堆出十几个线程，低配电视（2GB）上
 * 线程创建本身就贵；页面已退出时这些线程还会继续发请求并写缓存。
 *
 * 现在改为**固定 2 线程的守护线程池** + **同 key 在途去重**：
 * - 不同 key 最多 2 路并发刷新，其余排队（不阻塞任何读路径，读仍立即返回旧值）；
 * - 同一个 key 正在刷新时不再重复提交，避免陈旧期内被多次读到就发多次请求。
 *
 * 刷新走 [ResponseCache.singleFlight] 合并：同一 key 若此刻已经有一次装载在跑
 * （无论是"未命中首次装载"还是"陈旧后台刷新"），第二次调用不会另发请求，
 * 而是挂起等同一个结果 —— 这就是"陈旧期连点两次刷新"只打一次接口的保证。
 */
internal object CacheRefresh {
    private val executor = java.util.concurrent.Executors.newFixedThreadPool(2) { r ->
        Thread(r, "jc-cache-refresh").apply { isDaemon = true }
    }
    // `Set.add` 返回 false 即「已在途中」，语义与 putIfAbsent 相同；
    // 用 newSetFromMap 而非 Map.putIfAbsent —— 后者是 API 24+，不在 desugar 白名单里
    // （Api24MethodGuardTest 会拦，minSdk 21 上真会 NoClassDefFoundError）
    private val inFlight: MutableSet<String> = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<String, Boolean>(),
    )

    fun submit(key: String, task: () -> Unit) {
        if (!inFlight.add(key)) return
        executor.execute {
            try {
                task()
            } finally {
                inFlight.remove(key)
            }
        }
    }
}

/** 陈旧先返回旧值并后台刷新；新鲜直接返回；未命中走 loader。playInfo 不适用（签名地址有时效）。 */
internal suspend fun <T> cachedValue(cache: ResponseCache<T>, key: String, loader: suspend () -> T): T {
    val snap = cache.get(key)
    if (snap != null) {
        if (!snap.fresh) {
            // 后台刷新同样经在途合并：若此刻已有一次装载在跑，这里直接放弃（不排第二个）
            CacheRefresh.submit(key) {
                kotlinx.coroutines.runBlocking {
                    runCatching { cache.put(key, cache.singleFlight.run(key) { loader() }) }
                }
            }
        }
        return snap.value
    }
    // 未命中：并发同一 key 只真打一次接口，其余等待者挂起拿同一结果
    val v = cache.singleFlight.run(key) { loader() }
    cache.put(key, v)
    return v
}
