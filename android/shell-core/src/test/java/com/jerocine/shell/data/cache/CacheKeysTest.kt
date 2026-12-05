package com.jerocine.shell.data.cache

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Task 27 切片三：key 拼装规则（纯函数，不依赖仓储）。 */
class CacheKeysTest {

    @Test
    fun filmsKeyContainsAllQueryAndPage() {
        val a = CacheKeys.films(null, null, 1L, null, null, null, null, "hot", 1, 30)
        val b = CacheKeys.films(null, null, 1L, null, null, null, null, "hot", 2, 30)
        assertNotEquals("翻页必须换 key", a, b)
    }

    @Test
    fun userKeysArePerUser() {
        assertNotEquals(
            CacheKeys.userHistory("userA", 1, 30),
            CacheKeys.userHistory("userB", 1, 30),
        )
        assertNotEquals(
            CacheKeys.userFavorites("anon", 1, 30),
            CacheKeys.userFavorites("userA", 1, 30),
        )
    }

    @Test
    fun liveChannelsAndEpgUseDifferentKeys() {
        assertNotEquals(CacheKeys.liveChannels(1L), CacheKeys.liveEpg(1L))
        assertEquals("liveCh|1", CacheKeys.liveChannels(1L))
    }
}
