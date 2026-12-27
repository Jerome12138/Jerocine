package com.jerocine.shell.update

import com.jerocine.shell.platform.KeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 下载进度与「忽略此版本」记忆（2026-12-15）。
 *
 * 进度这块锁的是**不撒谎**：总大小未知时不显示百分比（返回 -1、只给已下载量），
 * 已知时百分比夹在 0..100 —— 显示 103% 或永远 100% 都是"看起来在干活"的假象。
 */
class UpdateProgressTest {

    @Test
    fun `已知总大小 百分比与文案`() {
        val p = DownloadProgress(downloaded = 512 * 1024, total = 1024 * 1024)
        assertEquals(50, p.percent)
        assertEquals("50%  512 KB / 1.0 MB", p.label())
    }

    @Test
    fun `总大小未知 不给百分比只给已下载量`() {
        val p = DownloadProgress(downloaded = 3 * 1024 * 1024L, total = 0)
        assertEquals(-1, p.percent)
        assertEquals("已下载 3.0 MB", p.label())
    }

    @Test
    fun `百分比夹在 0 到 100`() {
        assertEquals(0, DownloadProgress(0, 100).percent)
        assertEquals(100, DownloadProgress(200, 100).percent)
        assertEquals(100, DownloadProgress(100, 100).percent)
    }

    @Test
    fun `忽略名单 存取与清除`() {
        val store = MemStore()
        val prefs = UpdatePrefs(store)

        assertEquals("初始为 0（没忽略过）", 0L, prefs.ignoredVersionCode())

        prefs.setIgnoredVersionCode(1201)
        assertEquals(1201L, prefs.ignoredVersionCode())
        assertEquals("存在共享 prefs 而不是私有文件", "1201", store.map["update_ignored_code"])

        prefs.clearIgnored()
        assertEquals(0L, prefs.ignoredVersionCode())

        // 脏数据（旧版本写成非数字）不能把逻辑带崩，按"没忽略"处理
        store.map["update_ignored_code"] = "v1.2.0"
        assertEquals(0L, prefs.ignoredVersionCode())
    }

    @Test
    fun `安装包文件名 消毒非法字符 不越出目录`() {
        assertEquals("Jerocine-1.2.0.apk", UpdateNaming.apkFileName("1.2.0"))
        // 斜杠会被拼成子目录 —— 必须换掉
        assertEquals("Jerocine-1_2_0.apk", UpdateNaming.apkFileName("1/2/0"))
        assertEquals("Jerocine-.._..x.apk", UpdateNaming.apkFileName("../..x"))
        assertEquals("Jerocine-1.1.0_beta.apk", UpdateNaming.apkFileName(" 1.1.0 beta "))
        // 空 / 无字母数字 → latest，别生成 "Jerocine-.apk"
        assertEquals("Jerocine-latest.apk", UpdateNaming.apkFileName(""))
        assertEquals("Jerocine-latest.apk", UpdateNaming.apkFileName(null))
        assertEquals("Jerocine-latest.apk", UpdateNaming.apkFileName("..."))
    }

    private class MemStore : KeyValueStore {
        val map = mutableMapOf<String, String?>()
        override fun getString(key: String, def: String?): String? = map[key] ?: def
        override fun putString(key: String, value: String?) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }
}