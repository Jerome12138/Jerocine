package com.jerocine.shell.motion

/** 动效档位：静态（无位移/无动画）或完整动效。 */
enum class MotionTier { STATIC, FULL }

/**
 * 动效语义（M3 Task 17 / 规格 §5.5.2），纯函数。
 *
 * <p>`mode` 沿用用户设置里的三态字符串（与 `TokenStore.reduceMotion` 同值域）：
 * - `on`  → [MotionTier.STATIC]：用户关掉动效，恒静态
 * - `off` → [MotionTier.FULL]：用户强制完整动效，**不看系统开关、不看档位**（D2）
 * - 其它（`auto`，含未知值的安全默认）→ 系统关动画 → STATIC；档位 LITE → STATIC；否则 FULL
 */
object MotionPolicy {

    fun resolve(mode: String, tier: VisualTier, systemAnimationOn: Boolean): MotionTier = when (mode) {
        "on" -> MotionTier.STATIC
        "off" -> MotionTier.FULL
        else -> if (!systemAnimationOn || tier == VisualTier.LITE) MotionTier.STATIC else MotionTier.FULL
    }
}