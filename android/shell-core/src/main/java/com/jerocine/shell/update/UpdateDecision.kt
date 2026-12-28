package com.jerocine.shell.update

/** 更新决策结果：是否该提示更新，以及是否强制。 */
data class UpdateDecision(val available: Boolean, val force: Boolean) {
    companion object {
        val None = UpdateDecision(available = false, force = false)
    }
}

/**
 * 纯函数更新决策（M4 Task 22）——不读 prefs、不联网、不弹窗，便于单测。
 *
 * 规则（逐条对应规格 §5.6）：
 * 1. 无版本记录 / `apkUrl` 为空 → 不提示（装不上就不提示，避免死循环）
 * 2. **版本号 + 构建号一起判**（2026-12-28 用户口径）：版本号（点分数字，如 1.2.0）更大的
 *    算新版本；版本号相同（或任一侧解析不了，如老包 versionName 为空）时退回只看 versionCode。
 *    版本号更小则不是新版本 —— 服务端已保证同渠道 versionCode 单调递增、版本号不回退，
 *    真出现这种脏数据时宁可不提示也不给用户"降级更新"。
 * 3. `force = true` → **提示且强制**，不受「已忽略」影响（强制更新优先）
 * 4. 已忽略同一个 `versionCode` 且非手动 → 不提示
 * 5. 其余 → 提示，强制位取服务端值
 */
object UpdateDecider {

    fun decide(
        currentVersionCode: Long,
        latest: AppVersion?,
        ignoredVersionCode: Long = 0,
        manual: Boolean = false,
        currentVersionName: String = "",
    ): UpdateDecision {
        if (latest == null) return UpdateDecision.None
        if (latest.apkUrl.isBlank()) return UpdateDecision.None
        if (!isNewerVersion(currentVersionName, currentVersionCode, latest)) return UpdateDecision.None
        if (latest.force) return UpdateDecision(available = true, force = true)
        if (!manual && ignoredVersionCode > 0 && latest.versionCode == ignoredVersionCode) {
            return UpdateDecision.None
        }
        return UpdateDecision(available = true, force = false)
    }

    /**
     * 服务端那条版本是否比本机的新（版本号 + 构建号一起判）。
     *
     * - 两侧版本号都能解析且不相等 → 以版本号为准（大者新）；
     * - 版本号相等 / 任一侧解析不了（空串、非点分数字）→ 退回 `versionCode > 当前构建号`。
     */
    internal fun isNewerVersion(currentVersionName: String, currentVersionCode: Long, latest: AppVersion): Boolean {
        val cmp = compareVersionNames(latest.versionName, currentVersionName)
        if (cmp != null && cmp != 0) return cmp > 0
        return latest.versionCode > currentVersionCode
    }

    /**
     * 点分数字版本号比较：返回 -1 / 0 / 1；任一侧解析不了（空串、带后缀、非数字段）→ null。
     * 缺位按 0 补（1.2 与 1.2.0 相等），允许前缀 v/V。与 web `compareVersionNames` 同口径。
     */
    internal fun compareVersionNames(a: String?, b: String?): Int? {
        val pa = parseVersionParts(a) ?: return null
        val pb = parseVersionParts(b) ?: return null
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return if (x < y) -1 else 1
        }
        return 0
    }

    /** "v1.2.0" → [1, 2, 0]；不是纯点分数字返回 null。 */
    internal fun parseVersionParts(v: String?): List<Int>? {
        val t = v?.trim().orEmpty().removePrefix("v").removePrefix("V")
        if (t.isEmpty()) return null
        val out = ArrayList<Int>()
        for (seg in t.split(".")) {
            if (seg.isEmpty() || seg.any { !it.isDigit() }) return null
            out.add(seg.toIntOrNull() ?: return null)
        }
        return out
    }
}
