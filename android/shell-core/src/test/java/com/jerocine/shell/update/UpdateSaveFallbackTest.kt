package com.jerocine.shell.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 安装包落盘兜底的纯逻辑（2026-12-27，用户：「如果这些都装不了，能不能下载安装包到某处，
 * 然后让用户自行点击安装」）。
 *
 * 锁三件事：
 * 1. API 29+ 走 MediaStore（**不要**存储权限），API<29 才走公共目录 + 写权限；
 * 2. 相对路径必须是 `Download/Jerocine`（系统里下载目录叫 Download，**单数** ——
 *    写成 Downloads 会多出一个系统不认识的新目录，用户按提示去找就找不到）；
 * 3. 文件名保证以 .apk 结尾、去掉 `/` 之类会撑爆 MediaStore DISPLAY_NAME 的字符。
 */
class UpdateSaveFallbackTest {

    @Test
    fun `API 29 及以上用 MediaStore 不需要权限`() {
        val plan = UpdateSaveFallback.planFor(29)
        assertEquals(UpdateSaveFallback.Strategy.MEDIA_STORE, plan.strategy)
        assertFalse("MediaStore.Downloads 不需要存储权限", plan.needsWritePermission)
        val newer = UpdateSaveFallback.planFor(34)
        assertEquals(UpdateSaveFallback.Strategy.MEDIA_STORE, newer.strategy)
    }

    @Test
    fun `API 28 及以下走公共下载目录 需要写权限`() {
        val plan = UpdateSaveFallback.planFor(28)
        assertEquals(UpdateSaveFallback.Strategy.LEGACY_PUBLIC_DIR, plan.strategy)
        assertTrue("旧系统写公共目录要 WRITE_EXTERNAL_STORAGE", plan.needsWritePermission)
        assertEquals(UpdateSaveFallback.Strategy.LEGACY_PUBLIC_DIR, UpdateSaveFallback.planFor(21).strategy)
    }

    @Test
    fun `保存路径是系统认的 Download 目录下的 Jerocine 子目录`() {
        // 系统里公共下载目录的系统名是 Download（单数）—— 写错成 Downloads/ 会多出一个新目录
        assertEquals("Download/Jerocine", UpdateSaveFallback.RELATIVE_DIR)
        assertEquals("下载/Jerocine", UpdateSaveFallback.USER_LABEL)
        for (sdk in intArrayOf(21, 28, 29, 34)) {
            assertEquals(UpdateSaveFallback.RELATIVE_DIR, UpdateSaveFallback.planFor(sdk).relativeDir)
            assertEquals(UpdateSaveFallback.USER_LABEL, UpdateSaveFallback.planFor(sdk).userLabel)
        }
    }

    @Test
    fun `文件名规整 补 apk 后缀 去掉路径分隔符`() {
        assertEquals("Jerocine-1.2.0.apk", UpdateSaveFallback.displayName("Jerocine-1.2.0.apk"))
        assertEquals("Jerocine-1.2.0.apk", UpdateSaveFallback.displayName("Jerocine-1.2.0"))
        assertEquals("evil.apk", UpdateSaveFallback.displayName("../../evil.apk"))
        assertEquals("b.apk", UpdateSaveFallback.displayName("a/b.apk"))
        assertEquals("a_b_c.apk", UpdateSaveFallback.displayName("a:b*c"))
        assertTrue("空名也要落到一个可用的 .apk", UpdateSaveFallback.displayName("  ").endsWith(".apk"))
    }

    @Test
    fun `同名同目录的旧条目才算「本次要覆盖的那一份」`() {
        // 2026-12-27 复审 ⑤：重复保存要覆盖、不能堆出 xxx (1).apk
        assertTrue(
            "同名 + 同目录 → 是同一份（应删旧再插）",
            UpdateSaveFallback.isSameSaveTarget("Jerocine-1.2.0.apk", "Download/Jerocine", "Jerocine-1.2.0.apk", "Download/Jerocine"),
        )
        assertTrue(
            "MediaStore 会把 RELATIVE_PATH 存成带尾斜杠的形态，也要认",
            UpdateSaveFallback.isSameSaveTarget("Jerocine-1.2.0.apk", "Download/Jerocine/", "Jerocine-1.2.0.apk", "Download/Jerocine"),
        )
        assertFalse(
            "不同目录同名的不是这一份（不能误删别的目录里的文件）",
            UpdateSaveFallback.isSameSaveTarget("Jerocine-1.2.0.apk", "Download/Other", "Jerocine-1.2.0.apk", "Download/Jerocine"),
        )
        assertFalse(
            "同目录不同名的更不是（别的版本/别的文件）",
            UpdateSaveFallback.isSameSaveTarget("Jerocine-1.1.0.apk", "Download/Jerocine", "Jerocine-1.2.0.apk", "Download/Jerocine"),
        )
        assertFalse(
            "目录前缀像但不是同名目录（Download/JerocineX）不能误伤",
            UpdateSaveFallback.isSameSaveTarget("Jerocine-1.2.0.apk", "Download/JerocineX", "Jerocine-1.2.0.apk", "Download/Jerocine"),
        )
        assertFalse(
            "缺 RELATIVE_PATH 的旧记录（null）不能当成同一份",
            UpdateSaveFallback.isSameSaveTarget("Jerocine-1.2.0.apk", null, "Jerocine-1.2.0.apk", "Download/Jerocine"),
        )
    }
}