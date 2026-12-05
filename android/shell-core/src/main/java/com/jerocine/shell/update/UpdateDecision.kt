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
 * 2. `versionCode <= 当前` → 不提示（相等/更旧）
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
    ): UpdateDecision {
        if (latest == null) return UpdateDecision.None
        if (latest.apkUrl.isBlank()) return UpdateDecision.None
        if (latest.versionCode <= currentVersionCode) return UpdateDecision.None
        if (latest.force) return UpdateDecision(available = true, force = true)
        if (!manual && ignoredVersionCode > 0 && latest.versionCode == ignoredVersionCode) {
            return UpdateDecision.None
        }
        return UpdateDecision(available = true, force = false)
    }
}
