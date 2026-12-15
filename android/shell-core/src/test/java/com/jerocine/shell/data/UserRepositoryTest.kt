package com.jerocine.shell.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserRepositoryTest {
    @Test
    fun toggleFavoriteAddsWhenMovieIsNotFavorited() = runTest {
        val api = FakeUserApi()
        val repo = UserRepository(api)

        val favorited = repo.toggleFavorite(42)

        assertTrue(favorited)
        assertTrue(api.favorites.contains(42))
    }

    @Test
    fun toggleFavoriteRemovesWhenMovieIsFavorited() = runTest {
        val api = FakeUserApi(mutableSetOf(42))
        val repo = UserRepository(api)

        val favorited = repo.toggleFavorite(42)

        assertFalse(favorited)
        assertFalse(api.favorites.contains(42))
    }

    @Test
    fun clearHistoryDeletesAllHistoryItems() = runTest {
        val api = FakeUserApi(historyIds = mutableSetOf(1, 2))
        val repo = UserRepository(api)

        val cleared = repo.historyClear()

        assertTrue(cleared)
        assertTrue(api.historyIds.isEmpty())
    }

    @Test
    fun saveSkipSettingClampsNegativeValuesAndCallsApi() = runTest {
        val api = FakeUserApi()
        val repo = UserRepository(api)

        val saved = repo.saveSkipSetting(mid = 7, intro = -10, outro = 45)

        assertTrue(saved)
        assertEquals(7L, api.savedSkipMid)
        assertEquals(0, api.savedSkip?.intro)
        assertEquals(45, api.savedSkip?.outro)
    }
    @Test
    fun writeThenReadReturnsFreshValue() = runTest {
        val api = FakeUserApi()
        val repo = UserRepository(api, com.jerocine.shell.data.cache.ResponseCaches(), userKey = { "userA" })
        // 1) 先把空列表缓存住
        assertEquals(0, repo.favoriteList().size)
        val before = api.listCalls
        // 2) 写入收藏（写后应立即失效）
        api.addFavorite(FavoriteReq(42))
        repo.addFavorite(42)
        // 3) 立刻读 —— 必须是新值，不能再是缓存的空列表
        assertEquals(1, repo.favoriteList().size)
        assertTrue(api.listCalls > before)
    }

    // ---- 复审补：用户维度 key 与换账号清理（跨用户串数据的回归保护）----

    @Test
    fun tokenKeyIsStableAndDistinguishesUsers() {
        val a1 = UserRepository.tokenKey("token-A")
        val a2 = UserRepository.tokenKey("token-A")
        val b = UserRepository.tokenKey("token-B")
        assertEquals("同一 token 必须恒定，否则每次读都 miss", a1, a2)
        assertTrue("不同 token 必须不同 key，否则会跨用户命中", a1 != b)
        assertEquals("未登录固定 anon", "anon", UserRepository.tokenKey(null))
        assertEquals("空串也按未登录", "anon", UserRepository.tokenKey("  "))
    }

    @Test
    fun anotherUserNeverHitsPreviousUserCache() = runTest {
        val shared = com.jerocine.shell.data.cache.ResponseCaches()
        val apiA = FakeUserApi(mutableSetOf(1L))
        val apiB = FakeUserApi(mutableSetOf(2L))
        val repoA = UserRepository(apiA, shared, userKey = { "userA" })
        val repoB = UserRepository(apiB, shared, userKey = { "userB" })

        // A 读一次 → 进缓存
        assertEquals(listOf(1L), repoA.favoriteList().map { it.mid })
        assertEquals(1, apiA.listCalls)

        // B 读 → 必须重新请求（不得命中 A 的 key），且看到自己的数据
        assertEquals(listOf(2L), repoB.favoriteList().map { it.mid })
        assertEquals("B 读了上一个人的缓存就会泄露隐私", 1, apiB.listCalls)
    }

    @Test
    fun clearUserCacheForcesRefetch() = runTest {
        val api = FakeUserApi(mutableSetOf(9L))
        val repo = UserRepository(api, com.jerocine.shell.data.cache.ResponseCaches(), userKey = { "userA" })
        repo.favoriteList()
        val afterFirst = api.listCalls
        repo.clearUserCache()
        repo.favoriteList()
        assertEquals("退出/换账号后必须重打接口", afterFirst + 1, api.listCalls)
    }

    @Test
    fun cacheHitSecondReadWithoutWrite() = runTest {
        val api = FakeUserApi()
        val repo = UserRepository(api, com.jerocine.shell.data.cache.ResponseCaches(), userKey = { "userA" })
        assertEquals(0, repo.favoriteList().size)
        val afterFirst = api.listCalls
        assertEquals(0, repo.favoriteList().size)
        assertEquals("第二次读必须命中缓存", afterFirst, api.listCalls)
    }
}

private class FakeUserApi(
    val favorites: MutableSet<Long> = mutableSetOf(),
    val historyIds: MutableSet<Long> = mutableSetOf(),
) : UserApi {
    var savedSkipMid: Long = 0
    var savedSkip: SkipReq? = null
    var listCalls: Int = 0

    override suspend fun me(): MeResp = MeResp()

    override suspend fun historyList(page: Int, size: Int): Paginated<HistoryItem> = Paginated()

    override suspend fun upsertHistory(body: HistoryReq) = Unit

    override suspend fun historyDelete(mid: Long) {
        historyIds.remove(mid)
    }

    override suspend fun historyClear() {
        historyIds.clear()
    }

    override suspend fun favoriteList(page: Int, size: Int): Paginated<FavoriteItem> {
        listCalls++
        return Paginated(list = favorites.map { FavoriteItem(mid = it) })
    }

    override suspend fun addFavorite(body: FavoriteReq) {
        favorites.add(body.mid)
    }

    override suspend fun favoriteRemove(mid: Long) {
        favorites.remove(mid)
    }

    override suspend fun checkFavorite(mid: Long): Map<String, Boolean> =
        mapOf("favorited" to favorites.contains(mid))

    override suspend fun skipSettings(): List<SkipSetting> = emptyList()

    override suspend fun skipSave(mid: Long, body: SkipReq) {
        savedSkipMid = mid
        savedSkip = body
    }
}
