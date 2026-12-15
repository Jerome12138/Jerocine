package com.jerocine.shell.data

import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/** Jerocine /api/v1 公开接口（响应无信封，直接是数据） */
interface JerocineApi {

    @GET("home")
    suspend fun home(): HomeResp

    @GET("categories")
    suspend fun categories(): List<NavCategory>

    /** 后台轮播位（2026-12-13）：hero 的数据源，web 端同款接口 */
    @GET("banners")
    suspend fun banners(): List<BannerItem>

    @GET("films")
    suspend fun films(
        @Query("keyword") keyword: String? = null,
        @Query("pid") pid: Long? = null,
        @Query("category") category: Long? = null,
        @Query("plot") plot: String? = null,
        @Query("area") area: String? = null,
        @Query("language") language: String? = null,
        @Query("year") year: Int? = null,
        @Query("sort") sort: String? = null,
        @Query("page") current: Int = 1,
        @Query("size") size: Int = 30
    ): CardPage

    @GET("categories/{pid}/filters")
    suspend fun filters(@Path("pid") pid: Long): FilmFilters

    @GET("films/classify")
    suspend fun classify(@Query("pid") pid: Long): ClassifyResp

    /**
     * 演员参演影片（M6 Task 34）。**姓名原样传**（`@Query` 由 Retrofit 编码一次，这里不再动手）；
     * `yearFrom`/`yearTo`/`pid` 为 null 时 Retrofit 不会拼进 query（未设置字段不出现）。
     */
    @GET("films/by-actor")
    suspend fun byActor(
        @Query("name") name: String,
        @Query("yearFrom") yearFrom: Int? = null,
        @Query("yearTo") yearTo: Int? = null,
        @Query("pid") pid: Long? = null,
        @Query("page") page: Int = 1,
        @Query("size") size: Int = 24,
    ): CardPage

    /** 演员页筛选维度（年份/分类计数）；首次进入取一次，翻页不重复取 */
    @GET("films/by-actor/facets")
    suspend fun actorFacets(@Query("name") name: String): ActorFacetsResp

    /** 热榜：query 由 `HotBoardQuery.of(...)` 产出（sort 必须显式传，见该类注释） */
    @GET("hotboard")
    suspend fun hotBoard(
        @Query("board") board: String? = null,
        @Query("pid") pid: Long? = null,
        @Query("year") year: Int? = null,
        @Query("area") area: String? = null,
        @Query("language") language: String? = null,
        @Query("sort") sort: String,
        @Query("page") page: Int = 1,
        @Query("size") size: Int = 24,
    ): CardPage

    @GET("hotboard/filters")
    suspend fun hotBoardFilters(): HotBoardFiltersResp

    /** 注册入口配置（模式 + 邮件通道）；账号引导页只用它决定文案，不在此页发起注册 */
    @GET("auth/register-config")
    suspend fun registerConfig(): RegisterConfigResp

    /**
     * 影片详情。`related=false` 时**不返回推荐**（服务端跳过推荐计算，快得多）——
     * 详情页用它先拿主信息渲染，再单独调 [filmRelated] 补推荐。
     */
    @GET("films/{mid}")
    suspend fun filmDetail(
        @Path("mid") mid: Long,
        @Query("related") withRelated: Boolean = true,
    ): FilmDetailResp

    @GET("films/{mid}/related")
    suspend fun filmRelated(@Path("mid") mid: Long): List<Card>

    @GET("films/{mid}/play")
    suspend fun playInfo(
        @Path("mid") mid: Long,
        @Query("source") source: String? = null,
        @Query("episode") episode: Int = 0
    ): PlayInfoResp

    // 设备码登录
    @POST("auth/device/code")
    suspend fun deviceCode(): DeviceCodeResp

    @POST("auth/device/poll")
    suspend fun devicePoll(@Body body: Map<String, String>): DevicePollResp

    @POST("auth/login")
    suspend fun login(@Body body: LoginReq): LoginResp

    @GET("app/version/latest")
    suspend fun latestVersion(@Query("channel") channel: Int = 0): com.jerocine.shell.update.AppVersion

    /** 同一端点的原始 JSON（M4 Task 24：策略字段需要原样解析，不能走类型化模型）。 */
    @GET("app/version/latest")
    suspend fun latestVersionRaw(@Query("channel") channel: Int = 0): String

    // 直播（公开）
    @GET("live/sources")
    suspend fun liveSources(): LiveSourcesResp

    @GET("live/sources/{id}/channels")
    suspend fun liveChannels(@Path("id") id: Long): LiveChannelsResp
}
