package com.jerocine.shell.settings

import com.jerocine.shell.data.SkipSetting

/** 生效的跳过秒数 */
data class SkipSeconds(val introSec: Int, val outroSec: Int) {
    val introMs: Int get() = introSec * 1000
    val outroMs: Int get() = outroSec * 1000
}

/**
 * 「跳过片头/片尾」与「自动连播」的取值策略（M6 Task 36）。纯函数，不碰存储与视图。
 *
 * **跨端对齐（核对结果）**：内置默认值落在**客户端**，不在服务端——
 * web `web/src/composables/useSkipSettings.ts:23-24` 定义 `DEFAULT_INTRO_SEC = 90` / `DEFAULT_OUTRO_SEC = 60`，
 * 取值顺序 `单片 ?? 全局默认 ?? 内置默认`；服务端 `/me/skip-settings` 只存**单片**（账号级），
 * **没有全局默认**这一层。所以安卓的全局默认也必须存在本地（与 web 的 `jc-skip-default` 同理），
 * 不能指望服务端下发；内置默认则在这里单点定义，与 web 的 90/60 保持一致。
 *
 * 自动连播：web `nativePlay.ts:23-27` 用 `localStorage['jerocine:autoPlayNext'] !== '0'`
 * ——默认**开**，只有显式 `"0"` 才是关。这里沿用同一判据，避免两端对「未设置」理解不同。
 */
object SkipPolicy {

    /** 与 web 的 DEFAULT_INTRO_SEC 一致 */
    const val DEFAULT_INTRO_SEC = 90

    /** 与 web 的 DEFAULT_OUTRO_SEC 一致 */
    const val DEFAULT_OUTRO_SEC = 60

    /** 自动连播默认开 */
    const val AUTO_NEXT_DEFAULT = true

    /**
     * 取值顺序：单片设置 → 全局默认 → 内置默认（整份配置回退，不做逐字段混搭——
     * 逐字段混搭会出现「片头用单片 5 秒、片尾用全局 20 秒」这种用户从没配过的组合）。
     *
     * @param enabled 用户是否开着「跳过片头尾」；关 → 0/0（不跳）
     */
    fun effective(single: SkipSetting?, global: SkipSetting?, enabled: Boolean = true): SkipSeconds {
        if (!enabled) return SkipSeconds(0, 0)
        val picked = single ?: global
        if (picked == null) return SkipSeconds(DEFAULT_INTRO_SEC, DEFAULT_OUTRO_SEC)
        return SkipSeconds(picked.intro.coerceAtLeast(0), picked.outro.coerceAtLeast(0))
    }

    /** 本地存量的字符串 → 是否开启自动连播（只有显式 "0" 才是关） */
    fun autoNextEnabled(stored: String?): Boolean = stored != "0"
}
