package com.jerocine.shell.router

import org.junit.Assert.assertEquals
import org.junit.Test

/** 四级优先级真值表（M4 Task 24）。纯函数，不依赖 Android。 */
class ShellRoutingTest {

    private fun route(
        user: String = "auto",
        canWeb: Boolean = true,
        remote: String = "auto",
        pct: Int = 0,
        id: String = "install-1",
    ) = ShellRouting.decide(user, canWeb, remote, pct, id).route

    @Test
    fun userExplicitWins() {
        assertEquals(ShellRoute.WEB, route(user = "web", canWeb = false, remote = "native"))
        assertEquals(ShellRoute.NATIVE, route(user = "native", canWeb = true, remote = "web"))
    }

    @Test
    fun deviceCannotWebForcesNative() {
        assertEquals(ShellRoute.NATIVE, route(canWeb = false, remote = "web"))
        assertEquals(ShellRoute.NATIVE, route(canWeb = false, pct = 0))
    }

    @Test
    fun remoteExplicitWinsOverBucket() {
        assertEquals(ShellRoute.WEB, route(remote = "web", pct = 100))
        assertEquals(ShellRoute.NATIVE, route(remote = "native", pct = 0))
    }

    @Test
    fun remoteAutoUsesBucket() {
        // pct=0 → 全部 Web；pct=100 → 全部原生
        assertEquals(ShellRoute.WEB, route(remote = "auto", pct = 0))
        assertEquals(ShellRoute.NATIVE, route(remote = "auto", pct = 100))
    }

    @Test
    fun missingRemoteFallsBackToAutoBucket() {
        assertEquals(ShellRoute.WEB, route(remote = "", pct = 0))
        assertEquals(ShellRoute.NATIVE, route(remote = "", pct = 100))
    }

    @Test
    fun bucketIsStableAndInRange() {
        val a = InstallId.bucket("install-1")
        val b = InstallId.bucket("install-1")
        assertEquals(a, b)
        for (i in 0 until 200) {
            val v = InstallId.bucket("id-$i")
            assertEquals(true, v in 0..99)
        }
    }

    @Test
    fun bucketBoundaries() {
        // 找出落在 0 与 99 的 id，验证边界判据
        val ids = (0 until 5000).map { "id-$it" }
        val zero = ids.first { InstallId.bucket(it) == 0 }
        val max = ids.first { InstallId.bucket(it) == 99 }
        assertEquals(ShellRoute.NATIVE, ShellRouting.decide("auto", true, "auto", 1, zero).route)
        assertEquals(ShellRoute.NATIVE, ShellRouting.decide("auto", true, "auto", 100, max).route)
        assertEquals(ShellRoute.WEB, ShellRouting.decide("auto", true, "auto", 99, max).route)
    }

    @Test
    fun pctClamped() {
        assertEquals(ShellRoute.NATIVE, ShellRouting.decide("auto", true, "auto", 150, "x").route)
        assertEquals(ShellRoute.WEB, ShellRouting.decide("auto", true, "auto", -5, "x").route)
    }
}
