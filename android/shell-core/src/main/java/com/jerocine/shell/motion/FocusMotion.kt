package com.jerocine.shell.motion

/**
 * 焦点动效的具体参数（M3 Task 18）。从 `tvshell` 的 `TvFocus.kt` 迁入 core，
 * 使「动效语义」只有一个判断点（[MotionPolicy]），View 侧只剩执行。
 *
 * @param scale      获得焦点时的缩放（1f = 不缩放）
 * @param durationMs 动画时长（0 = 直出，无动画）
 */
data class FocusMotion(val scale: Float, val durationMs: Long) {

    companion object {
        /** 静态：不缩放、无时长。 */
        val STATIC = FocusMotion(1f, 0L)

        /** 完整动效：既有口径 1.04 / 120ms（与原实现逐值一致）。 */
        val FULL = FocusMotion(1.04f, 120L)
    }
}

/**
 * 按用户设置 + 视觉档位 + 系统动画开关算出焦点动效参数。
 *
 * <p>判定委托 [MotionPolicy]，本函数只做「语义 → 参数」映射，不再自己判断字符串。
 */
fun focusMotion(mode: String, tier: VisualTier, systemAnimationOn: Boolean): FocusMotion =
    if (MotionPolicy.resolve(mode, tier, systemAnimationOn) == MotionTier.STATIC) {
        FocusMotion.STATIC
    } else {
        FocusMotion.FULL
    }

/**
 * 兼容重载（M3 Task 19 收口前保留）：等价于「FULL 档 + 系统动画开」，
 * 与改造前 `focusMotion(mode)` 的行为逐值一致（`on` → STATIC，其余 → FULL）。
 */
fun focusMotion(mode: String): FocusMotion = focusMotion(mode, VisualTier.FULL, true)