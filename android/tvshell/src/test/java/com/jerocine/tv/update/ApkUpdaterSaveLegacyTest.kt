package com.jerocine.tv.update

import android.Manifest
import android.app.Activity
import android.os.Environment
import com.jerocine.player.update.ApkUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

/**
 * 「保存安装包到公共下载目录」的两条系统路径里**能在 Robolectric 里真跑的那条**（API<29 公共目录）。
 *
 * 2026-12-27 复审 ⑤⑥：
 * 1. 同名重复保存 → 只留一份（覆盖，不是 `xxx (1).apk` 或两份同名/双份累积）；
 * 2. 取消 → 半截的 `.part` 临时文件被清掉、公共目录不留半截，且已存在的那份完好文件不受影响。
 *
 * ⚠️ 测试环境限制：tvshell 单测的 manifest 没声明 FileProvider（那是宿主 :app 声明一次），
 * 所以 `saveToPublicDownloads` 的返回值在单测里是 false（生成 content:// URI 时抛「找不到 provider」）——
 * 本类只断言**文件系统层面**的结果（文件数量/内容/.part 是否残留），不拿返回值当断言。
 * API 29+ 的 MediaStore 路径（含「同名旧条目先删再插」）触系统 ContentResolver，不可单测。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ApkUpdaterSaveLegacyTest {

    private fun newUpdater(): Pair<Activity, ApkUpdater> {
        val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        shadowOf(activity.application).grantPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        return activity to ApkUpdater(activity)
    }

    @Suppress("DEPRECATION")
    private fun downloadDir(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        "Jerocine",
    )

    private fun apkFile(activity: Activity, bytes: Int, fill: Byte = 1): File {
        val f = File(activity.cacheDir, "Jerocine-1.2.0.apk")
        FileOutputStream(f).use { out -> out.write(ByteArray(bytes) { fill }) }
        return f
    }

    @Test
    fun `同名重复保存只留一份 且内容是后一份（覆盖）`() {
        val (activity, updater) = newUpdater()
        val dir = downloadDir()
        if (dir.exists()) dir.listFiles()?.forEach { it.delete() }

        updater.saveToPublicDownloads(apkFile(activity, 512, 1), "Jerocine-1.2.0.apk")
        updater.saveToPublicDownloads(apkFile(activity, 1024, 2), "Jerocine-1.2.0.apk")

        val files = dir.listFiles()?.map { it.name } ?: emptyList()
        assertEquals("重复保存不能累积：目录里只该有一份", listOf("Jerocine-1.2.0.apk"), files)
        assertEquals("内容应是后一次保存的那份", 1024L, File(dir, "Jerocine-1.2.0.apk").length())
        assertFalse("不能留下 .part 临时文件", files.any { it.endsWith(".part") })
    }

    @Test
    fun `保存途中取消 不留半截文件 之前那份完好文件不受影响`() {
        val (activity, updater) = newUpdater()
        val dir = downloadDir()
        if (dir.exists()) dir.listFiles()?.forEach { it.delete() }

        // 先存成功一份（512 字节）
        updater.saveToPublicDownloads(apkFile(activity, 512, 1), "Jerocine-1.2.0.apk")
        val good = File(dir, "Jerocine-1.2.0.apk")
        assertTrue("前置：第一份应落盘", good.exists())

        // 再存一次但用户点了「取消保存」（取消信号在第一次检查时就是 true）
        val second = apkFile(activity, 2048, 3)
        val result = updater.saveToPublicDownloads(second, "Jerocine-1.2.0.apk", ApkUpdater.CancelSignal { true })

        assertEquals("取消：目录里仍只有那一份完好文件", listOf("Jerocine-1.2.0.apk"), dir.listFiles()?.map { it.name })
        assertEquals("取消的这次不能把旧的那份改坏（还是 512 字节）", 512L, good.length())
        assertFalse("不能留下 .part 半截文件", (dir.listFiles() ?: emptyArray()).any { it.name.endsWith(".part") })
        // 取消与失败是两回事：结果里用 cancelled 区分（壳层据此不弹失败框）
        assertTrue("取消要能被识别成 cancelled，而不是普通失败", result.cancelled)
    }
}