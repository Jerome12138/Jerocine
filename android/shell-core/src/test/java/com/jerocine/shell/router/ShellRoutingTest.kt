package com.jerocine.shell.router

import org.junit.Assert.assertEquals
import org.junit.Test

/** 四级优先级 + 启动期兜底真值表（M4 Task 24）。纯函数，不依赖 Android。 */
class ShellRoutingTest {

    private fun route(
        user: String = "auto",
        canWeb: Boolean = true,
        remote: String = "auto",
        pct: Int = 0,
        id: String = "install-1",
    ) = ShellRouting.decide(user, canWeb, remote, pct, id).route

    @Test
    fun deviceCannotWebForcesNativeEvenIfUserExplicitWeb() {
        // 硬约束：设备跑不了 Web 壳 → 恒原生，用户显式 web 也不例外
        assertEquals(ShellRoute.NATIVE, route(user = "web", canWeb = false, remote = "web"))
        assertEquals(ShellRoute.NATIVE, route(canWeb = false))
    }

    @Test
    fun userExplicitWinsWhenDeviceCanWeb() {
        assertEquals(ShellRoute.WEB, route(user = "web", remote = "native"))
        assertEquals(ShellRoute.NATIVE, route(user = "native", remote = "web"))
    }

    @Test
    fun remoteExplicitWinsOverBucket() {
        assertEquals(ShellRoute.WEB, route(remote = "web", pct = 100))
        assertEquals(ShellRoute.NATIVE, route(remote = "native", pct = 0))
    }

    @Test
    fun remoteAutoUsesBucket() {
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
        assertEquals(InstallId.bucket("install-1"), InstallId.bucket("install-1"))
        for (i in 0 until 200) {
            assertEquals(true, InstallId.bucket("id-$i") in 0..99)
        }
    }

    @Test
    fun bucketBoundaries() {
        // 规格：nativePercent>=100 全原生；bucket < percent 判原生；bucket==99 且 percent=99 判 Web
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

    // ---- 启动期兜底（M4 Task 24 下半） ----

    @Test
    fun cachedPolicyDecidesWithoutWaiting() {
        val d = ShellRouting.decideWithFallback("auto", true, ShellPolicy("native", 100), null, "id")
        assertEquals(ShellRoute.NATIVE, d.route)
    }

    @Test
    fun fetchedWithinTimeoutDecidesByPolicy() {
        val d = ShellRouting.decideWithFallback("auto", true, null, ShellPolicy("web", 0), "id")
        assertEquals(ShellRoute.WEB, d.route)
    }

    @Test
    fun timeoutFallsBackToDefaultAndKeepsLaunching() {
        // 超时：cached=null、fetched=null → 默认 auto/0 → 继续启动（不抛异常）
        val d = ShellRouting.decideWithFallback("auto", true, null, null, "id")
        assertEquals(ShellRoute.WEB, d.route)
        assertEquals(400L, SHELL_POLICY_WAIT_MS)
    }

    @Test
    fun deviceCannotWebWinsEvenIfPolicySaysWeb() {
        val d = ShellRouting.decideWithFallback("web", false, null, ShellPolicy("web", 0), "id")
        assertEquals(ShellRoute.NATIVE, d.route)
    }
}
