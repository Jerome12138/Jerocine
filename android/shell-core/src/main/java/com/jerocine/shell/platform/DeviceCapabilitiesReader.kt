package com.jerocine.shell.platform

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/**
 * 真实设备能力的读取器（M3 Task 17 / 规格 §5.4.3）。
 *
 * <p>抽出来的原因：`sdkInt` 与「总内存」这两个读法原先只写在 `DeviceProbe.RealCapabilities`
 * 里，而 `VisualTierResolver` 与设备诊断页也各自需要同一口径。三处共用一份读取实现，
 * 才能保证「诊断说达标、档位判定却降档」这类分裂不再出现。
 *
 * <p>R4：`android.os` / `android.app` / `android.content` 只允许出现在 `platform` 包 —— 本文件在其内。
 *
 * <p>逻辑与 `DeviceProbe.RealCapabilities` 改造前**逐行等价**（含 Service 取不到时返回 0）。
 */
object DeviceCapabilitiesReader {

    /** 当前系统 SDK（API 级别）。 */
    fun sdkInt(): Int = Build.VERSION.SDK_INT

    /**
     * 设备总内存（字节）。读不到时返回 **0**。
     *
     * <p>注意：0 在 [com.jerocine.shell.motion.VisualTierResolver] 里按**不达标**处理（D6），
     * 即读不到就降档 —— 宁可少效果，也不把老设备送进会崩的 Web 壳。
     */
    fun totalMemoryBytes(context: Context): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)
        return mi.totalMem ?: 0L
    }
}