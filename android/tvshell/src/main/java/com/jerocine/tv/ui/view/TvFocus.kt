package com.jerocine.tv.ui.view

import android.view.View
import com.jerocine.shell.motion.FocusMotion
import com.jerocine.shell.motion.focusMotion

// M3 Task 18：FocusMotion / focusMotion 已迁入 shell-core 的 com.jerocine.shell.motion
// （判定委托 MotionPolicy，这里只剩执行）。Task 19 会把 35 处调用点的 lambda 换成档位驱动。

fun View.installTvFocusAnimation(modeProvider: () -> String) {
    setOnFocusChangeListener { target, focused ->
        val motion = focusMotion(modeProvider())
        target.animate().cancel()
        target.animate()
            .scaleX(if (focused) motion.scale else 1f)
            .scaleY(if (focused) motion.scale else 1f)
            .setDuration(motion.durationMs)
            .start()
        target.translationZ = if (focused) 8f else 0f
    }
}

fun View.resetTvFocusAnimation() {
    animate().cancel()
    scaleX = 1f
    scaleY = 1f
    translationZ = 0f
}

fun View.revealTvContent(modeProvider: () -> String) {
    if (modeProvider() == "on") {
        alpha = 1f
        return
    }
    animate().cancel()
    alpha = 0f
    animate().alpha(1f).setDuration(150L).start()
}
