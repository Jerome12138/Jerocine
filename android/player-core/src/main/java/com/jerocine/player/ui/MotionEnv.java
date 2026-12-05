package com.jerocine.player.ui;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.animation.ValueAnimator;

import androidx.annotation.RequiresApi;

/**
 * 系统动画开关读取器（M3 Task 18）。
 *
 * <p>为什么要它：`auto` 档必须知道「系统是否关了动画」，否则 `auto` 与 `off` 无从区分
 * （改造前正是把 `auto` 当 `off`，见 TvFocus.kt 旧实现）。
 *
 * <p>两条口径：
 * - API ≥ 26：`ValueAnimator.areAnimatorsEnabled()`（系统自己算好的结论，含开发者选项）
 * - API 21–25：读 `Settings.Global.ANIMATOR_DURATION_SCALE`，`== 0f` 视为关闭
 *
 * <p>`player-core` 的 lint `NewApi` 是 **fatal**，所以 API 26 的方法单独放在
 * `@RequiresApi(26)` 的私有方法里，由 `Build.VERSION.SDK_INT` 守卫调用 —— 不在同一方法内
 * 混用高版本 API。
 */
public final class MotionEnv {

    private MotionEnv() {
    }

    /** 系统动画是否启用（读不到时**按启用**处理：宁可给动效，也不误判为关闭）。 */
    public static boolean animationsEnabled(Context context) {
        if (context == null) {
            return true;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return api26AnimationsEnabled();
        }
        return legacyScaleEnabled(context);
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private static boolean api26AnimationsEnabled() {
        return ValueAnimator.areAnimatorsEnabled();
    }

    /** API 21–25：ANIMATOR_DURATION_SCALE == 0 表示系统关掉了动画。 */
    private static boolean legacyScaleEnabled(Context context) {
        try {
            float scale = Settings.Global.getFloat(
                    context.getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f);
            return scale != 0f;
        } catch (Throwable t) {
            // 部分魔改 ROM 读不到该设置 —— 按启用处理
            Log.w("MotionEnv", "read ANIMATOR_DURATION_SCALE failed: " + t);
            return true;
        }
    }
}