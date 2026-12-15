package com.jerocine.shell.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class FilmRepositoryTest {
    @Test
    fun sameConditionSecondReadHitsCache() = runTest {
        val api = FakeJerocineApi()
        val repo = FilmRepository(api)
        repo.films(keyword = "a", current = 1)
        val afterFirst = api.filmsCalls
        repo.films(keyword = "a", current = 1)
        assertEquals("同条件二次读必须命中缓存", afterFirst, api.filmsCalls)
    }

    @Test
    fun loginReturnsTokenAndUserName() = runTest {
        val repo = FilmRepository(FakeJerocineApi())

        val result = repo.login(account = "testuser", password = "secret")

        assertEquals("tok", result.token)
        assertEquals("testuser", result.userName)
    }

    @Test
    fun latestVersionReturnsVersionMetadata() = runTest {
        val repo = FilmRepository(FakeJerocineApi())

        val result = repo.latestVersion()

        assertEquals(2, result.versionCode)
        assertEquals("0.2.0", result.versionName)
    }
}

private class FakeJerocineApi : JerocineApi {
    // M6 Task 37 新增注册配置接口：与本测试无关，给最小实现
    override suspend fun registerConfig(): RegisterConfigResp = RegisterConfigResp()

    // M6 Task 35 新增热榜接口：与本测试无关，给最小实现
    override suspend fun hotBoard(
        board: String?,
        pid: Long?,
        year: Int?,
        area: String?,
        language: String?,
        sort: String,
        page: Int,
        size: Int,
    ): CardPage = CardPage()

    override suspend fun hotBoardFilters(): HotBoardFiltersResp = HotBoardFiltersResp()

    // M6 Task 34 新增的演员页接口：fake 里给最小实现，避免为它改别的测试
    var byActorCalls: Int = 0
    var facetsCalls: Int = 0

    override suspend fun byActor(
        name: String,
        yearFrom: Int?,
        yearTo: Int?,
        pid: Long?,
        page: Int,
        size: Int,
    ): CardPage {
        byActorCalls++
        return CardPage()
    }

    override suspend fun actorFacets(name: String): ActorFacetsResp {
        facetsCalls++
        return ActorFacetsResp()
    }

    var filmsCalls: Int = 0
    override suspend fun home(): HomeResp = HomeResp()

    override suspend fun banners(): List<BannerItem> = emptyList()

    override suspend fun categories(): List<NavCategory> = emptyList()

    override suspend fun films(
        keyword: String?,
        pid: Long?,
        category: Long?,
        plot: String?,
        area: String?,
        language: String?,
        year: Int?,
        sort: String?,
        current: Int,
        size: Int
    ): CardPage {
        filmsCalls++
        return CardPage()
    }

    override suspend fun filters(pid: Long): FilmFilters = FilmFilters()

    override suspend fun classify(pid: Long): ClassifyResp = ClassifyResp()

    override suspend fun filmDetail(mid: Long): FilmDetailResp = FilmDetailResp()

    override suspend fun playInfo(mid: Long, source: String?, episode: Int): PlayInfoResp = PlayInfoResp()

    override suspend fun deviceCode(): DeviceCodeResp = DeviceCodeResp()

    override suspend fun devicePoll(body: Map<String, String>): DevicePollResp = DevicePollResp()

    override suspend fun login(body: LoginReq): LoginResp =
        LoginResp(userName = body.account, token = "tok")

    override suspend fun latestVersionRaw(channel: Int): String = "{}"
    override suspend fun latestVersion(channel: Int): com.jerocine.shell.update.AppVersion =
        com.jerocine.shell.update.AppVersion(versionCode = 2, versionName = "0.2.0")

    override suspend fun liveSources(): LiveSourcesResp = LiveSourcesResp()

    override suspend fun liveChannels(id: Long): LiveChannelsResp = LiveChannelsResp()
}
