package com.jerocine.shell.data

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 装配层守卫（M5 复审补）——**单测验过不等于生产接上**。
 *
 * 来由：`UserRepository.userKey` 的能力在 `UserRepositoryTest` 里被测过（手传 userA/userB），
 * 但 `ServiceLocator.rebuild()` 里从未传过它，于是生产恒用 `"anon"`：A 登录读收藏 → 缓存进
 * `fav|anon|1|30` → 退出（`logout()` 只清 token）→ B 登录 → 命中 A 的缓存，直接看到别人的
 * 收藏与观看历史。这类「测试绿、装配漏」的洞，纯逻辑用例永远测不到，只能在装配处断言。
 */
class UserCacheWiringTest {

    private fun locatorSource(): String {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !(File(dir, "settings.gradle").isFile && File(dir, "shell-core").isDirectory)) {
            dir = dir.parentFile
        }
        val f = File(dir, "shell-core/src/main/java/com/jerocine/shell/data/ServiceLocator.kt")
        assertTrue("找不到 ServiceLocator.kt（不允许静默通过）: ${f.absolutePath}", f.isFile)
        return f.readText()
    }

    @Test
    fun userRepositoryMustBeWiredWithUserKey() {
        val src = locatorSource()
        assertTrue(
            "ServiceLocator 构造 UserRepository 时必须传 userKey（否则生产恒 anon，跨用户串缓存）",
            src.contains("userKey ="),
        )
        assertTrue(
            "userKey 必须由 token 派生，不得写成常量",
            src.contains("UserRepository.tokenKey("),
        )
    }

    @Test
    fun logoutAndSaveTokenMustClearUserCache() {
        val src = locatorSource()
        val logout = src.substringAfter("fun logout()").substringBefore("}")
        assertTrue("退出登录必须清用户私有缓存", logout.contains("clearUserCache()"))
        val save = src.substringAfter("fun saveToken(").substringBefore("\n    }")
        assertTrue("换账号（token 变化）必须清用户私有缓存", save.contains("clearUserCache()"))
    }
}
