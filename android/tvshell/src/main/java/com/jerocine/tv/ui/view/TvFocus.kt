package com.jerocine.tv.ui.view

import android.view.View
import com.jerocine.shell.motion.FocusMotion

// M3 Task 18：FocusMotion / focusMotion 已迁入 shell-core 的 com.jerocine.shell.motion
// （判定委托 MotionPolicy，这里只剩执行）。Task 19 会把 35 处调用点的 lambda 换成档位驱动。

fun View.installTvFocusAnimation(modeProvider: () -> String = { com.jerocine.player.ui.JcVisual.currentMotionMode() }) {
    setOnFocusChangeListener { target, focused ->
        val motion = com.jerocine.player.ui.JcVisual.focusMotionFor(modeProvider())
        target.animate().cancel()
        target.animate()
            .scaleX(if (focused) motion.scale else 1f)
            .scaleY(if (focused) motion.scale else 1f)
            .setDuration(motion.durationMs)
            .start()
        target.translationZ = if (focused) FOCUS_TRANSLATION_Z else 0f
    }
}

fun View.resetTvFocusAnimation() {
    animate().cancel()
    scaleX = 1f
    scaleY = 1f
    translationZ = 0f
}

fun View.revealTvContent(
    modeProvider: () -> String = { com.jerocine.player.ui.JcVisual.currentMotionMode() },
) {
    // 时长 0 = 直出；否则淡入。判定在 JcVisual/MotionPolicy 一处，View 层不再自己比字符串。
    val durationMs = com.jerocine.player.ui.JcVisual.revealDurationFor(modeProvider())
    if (durationMs == 0L) {
        alpha = 1f
        return
    }
    animate().cancel()
    alpha = 0f
    animate().alpha(1f).setDuration(durationMs).start()
}

/**
 * 影片卡专用焦点动效（2026-12-13）。
 *
 * 与 [installTvFocusAnimation] 的区别：**缩放幅度不跟随视觉档位**。
 *
 * 为什么这么定：LITE 档（SDK<24 或内存<2G，投影仪就是这一档）的 MotionPolicy 返回 STATIC，
 * 缩放恒为 1f —— 于是低配设备上「焦点选中卡片」完全没有视觉反馈。用户第 9 条问
 * 「选中时不会稍微放大一点吗」，正是在 LITE 设备上看到的。
 *
 * 判断依据：「聚焦时稍微放大」在 10-foot UI 上属于**可发现性**（用户得知道遥控器选到了哪），
 * 不是装饰动效；带宽紧张的低配设备恰恰更看不清，最不该关掉它。
 * 所以这里：**缩放恒定 1.10（web card 是 1.18，用户要求 10%）**，只有动画时长跟随档位
 * （LITE 直出、FULL 120ms）。用户手动关动效时也是「直出放大」，焦点指示不消失。
 */
fun View.installTvCardFocusAnimation(
    modeProvider: () -> String = { com.jerocine.player.ui.JcVisual.currentMotionMode() },
) {
    setOnFocusChangeListener { target, focused ->
        val motion = com.jerocine.player.ui.JcVisual.focusMotionFor(modeProvider())
        val scale = if (focused) CARD_FOCUS_SCALE else 1f
        target.animate().cancel()
        target.animate()
            .scaleX(scale)
            .scaleY(scale)
            // 时长仍跟随档位：LITE/关动效 = 0（直出），FULL = 120ms
            .setDuration(motion.durationMs)
            .start()
        target.translationZ = if (focused) FOCUS_TRANSLATION_Z else 0f
    }
}

/** 卡片聚焦缩放：web `--jc-tv-focus-scale-card` 是 1.18，用户要求约 10% → 1.10 */
/**
 * 卡片聚焦放大倍数（2026-12-13 用户第 4 条：10% 太大，改 5%）。
 * 同时减小了「放大后超出卡片边界、被邻居或外层容器裁掉」的概率。
 */
const val CARD_FOCUS_SCALE = 1.05f

/**
 * 聚焦时把控件抬到的 Z（2026-12-15）。
 *
 * 原本是两个地方各写一个魔数 `8f`，现在收成一个常量 —— 因为**同层里还有别的元素
 * 需要叠在上面**（详情页「立即播放」按钮里的准备中转圈）。Z 高的先赢过"书写顺序"，
 * 所以那些元素必须显式取一个更大的值；有了这个常量，单测才能断言"它确实更大"。
 */
const val FOCUS_TRANSLATION_Z = 8f
