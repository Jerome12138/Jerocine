package com.jerocine.shell.motion

/**
 * 视觉档位判定的**唯一阈值来源**（M3 Task 17 / 规格 §5.5.1）。
 *
 * <p>`JcDeviceDiagnostics.MIN_SDK` / `MIN_MEMORY_GB` 与 `DeviceProbe` 的别名链现在都指向这里，
 * 不再各自写字面量 —— 否则「诊断说能跑、路由判原生」这类口径分裂必然复现。
 *
 * <p>口径（D1 + D6 已定）：
 * - `sdkInt < 24` **或** 总内存 < 2 GiB → [VisualTier.LITE]
 * - 两者同时达标 → [VisualTier.FULL]
 * - **内存读到 0（读不到）= 不达标 → LITE**：宁可降档，也不把老设备送进会崩的 Web 壳
 *
 * <p>纯函数、无 Android 依赖，可直接 JVM 单测。
 */
object VisualTierResolver {

    /** 能从「现代档」受益的最低 Android SDK（API 24 = 7.0）。 */
    const val MIN_SDK = 24

    /** 达标所需的最低总内存（GB）。 */
    const val MIN_MEMORY_GB = 2L

    /** 达标所需的最低总内存（字节）—— 与 [MIN_MEMORY_GB] 同源换算，不手写字面量。 */
    const val MIN_MEMORY_BYTES = MIN_MEMORY_GB * 1024L * 1024L * 1024L

    fun resolve(sdkInt: Int, totalMemBytes: Long): VisualTier =
        if (sdkInt < MIN_SDK || totalMemBytes < MIN_MEMORY_BYTES) VisualTier.LITE else VisualTier.FULL
}