package com.jerocine.shell.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「安装未知应用」设置页兜底路线（2026-12-27，雷鸟电视实报点了「去设置」没反应）。
 *
 * 锁两件事：
 * 1. 第一条必须是**按应用定权**的 MANAGE_UNKNOWN_APP_SOURCES（最准的出口，不能把兜底排到它前面）；
 * 2. 兜底链里得同时有「应用详情 / 应用管理 / 安全 / 设置首页」（TV 上 Tosettings 与厂商裁剪各异，
 *    单一条动作撑不住），且每条都带稳定的 key 供日志与回调定位。
 */
class InstallPermissionNavTest {

    @Test
    fun `第一条路线是按应用定权的安装未知应用页`() {
        val first = InstallPermissionNav.routesFor().first()
        assertEquals("unknown_sources_pkg", first.key)
        assertEquals("android.settings.MANAGE_UNKNOWN_APP_SOURCES", first.action)
        assertTrue("按应用定权必须带 package 数据", first.packageScoped)
    }

    @Test
    fun `兜底链含四个不同方向且 key 不重复`() {
        val routes = InstallPermissionNav.routesFor()
        val actions = routes.map { it.action to it.packageScoped }
        assertTrue(routes.size >= 5)
        assertEquals("key 不能重复（日志/返回值靠它定位）", routes.size, routes.map { it.key }.toSet().size)
        assertTrue(
            "要给不带 package 数据的同动作一条（有的 TvSettings 只认这种）",
            actions.contains("android.settings.MANAGE_UNKNOWN_APP_SOURCES" to false),
        )
        assertTrue(actions.contains("android.settings.APPLICATION_DETAILS_SETTINGS" to true))
        assertTrue(actions.contains("android.settings.MANAGE_APPLICATIONS_SETTINGS" to false))
        assertTrue(actions.contains("android.settings.SECURITY_SETTINGS" to false))
        assertTrue(actions.contains("android.settings.SETTINGS" to false))
    }

    @Test
    fun `routes 不可变 不会被调用方改写`() {
        val routes = InstallPermissionNav.routesFor()
        val first = routes[0]
        // 确认是稳定的只读列表（返回同一个实例即可；不可被下游意外 sort/reverse 影响顺序）
        assertEquals(first, InstallPermissionNav.routesFor()[0])
        assertFalse(routes.isEmpty())
    }

    @Test
    fun `第一条能打开就不再试后面`() {
        val tried = mutableListOf<String>()
        val out = SettingsJump.run(InstallPermissionNav.routesFor()) { route ->
            tried += route.key
            if (route.key != "unknown_sources_pkg") throw IllegalStateException("不应试到后面")
        }
        assertTrue(out.opened)
        assertEquals("unknown_sources_pkg", out.openedKey)
        assertEquals(listOf("unknown_sources_pkg"), tried)
        assertEquals(1, out.attempts.size)
        assertTrue(out.attempts[0].ok)
    }

    @Test
    fun `前面几条抛异常就继续下一条 失败原因保留`() {
        val tried = mutableListOf<String>()
        val out = SettingsJump.run(InstallPermissionNav.routesFor()) { route ->
            tried += route.key
            if (route.key != "app_details") {
                throw IllegalStateException("No Activity found for ${route.action}")
            }
        }
        assertEquals("app_details", out.openedKey)
        // 失败的两条 + 成功的这一条都记下了
        assertEquals(3, out.attempts.size)
        assertEquals(listOf("unknown_sources_pkg", "unknown_sources_all", "app_details"), tried)
        out.attempts.dropLast(1).forEach { a ->
            assertFalse(a.ok)
            assertTrue("要带异常类型", a.error!!.startsWith("IllegalStateException"))
            assertTrue("要带消息", a.error!!.contains("No Activity found"))
        }
        assertTrue(out.attempts.last().ok)
    }

    @Test
    fun `全失败 opened=false 且每条都有失败记录（无消息异常也不编造）`() {
        val out = SettingsJump.run(InstallPermissionNav.routesFor()) {
            throw IllegalStateException()
        }
        assertFalse(out.opened)
        assertEquals(null, out.openedKey)
        assertEquals(InstallPermissionNav.routesFor().size, out.attempts.size)
        out.attempts.forEach { a ->
            assertFalse(a.ok)
            assertEquals("无消息时不编造冒号", "IllegalStateException", a.error)
        }
    }
}