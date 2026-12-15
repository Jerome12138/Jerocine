package com.jerocine.player.ui;

import android.content.Context;
import android.os.Build;

import com.jerocine.shell.data.ServiceLocator;
import com.jerocine.shell.motion.FocusMotion;
import com.jerocine.shell.motion.FocusMotionKt;
import com.jerocine.shell.motion.MotionPolicy;
import com.jerocine.shell.motion.MotionTier;
import com.jerocine.shell.motion.VisualTier;
import com.jerocine.shell.motion.VisualTierResolver;
import com.jerocine.shell.platform.DeviceCapabilitiesReader;

/**
 * 视觉/动效的**统一门面**（M3 Task 19）。
 *
 * <p>存在的理由：此前 `TvFocus.kt` 每次都要 `ServiceLocator.tokenStore.reduceMotion` 现读，
 * 33 处调用点各自把字符串传进来 —— 既重复，又让「档位」与「动效语义」散落在 View 层。
 * 现在 View 层只问门面，门面把「档位 + 系统动画 + 用户三态」一次性解析并缓存。
 *
 * <p>档位与系统动画只在进程启动时解析一次（[#init]），之后只读缓存 —— 避免每次焦点移动
 * 都去读内存/系统设置。
 *
 * <p>R4：本类在 `player-core`，只做转发，不直接碰 `android.content` 之外的平台 API。
 */
public final class JcVisual {

    private static volatile VisualTier cachedTier;
    private static volatile Boolean cachedSystemAnimOn;

    private JcVisual() {
    }

    /** 进程启动时解析一次：档位（内存/SDK）+ 系统动画开关。 */
    public static void init(Context context) {
        if (context == null) {
            return;
        }
        Context app = context.getApplicationContext();
        if (cachedTier == null) {
            cachedTier = VisualTierResolver.INSTANCE.resolve(
                    Build.VERSION.SDK_INT,
                    DeviceCapabilitiesReader.INSTANCE.totalMemoryBytes(app));
        }
        if (cachedSystemAnimOn == null) {
            cachedSystemAnimOn = MotionEnv.animationsEnabled(app);
        }
    }

    /** 当前视觉档位（未初始化时按 FULL —— 宁可多效果，由调用方决定是否降档）。 */
    public static VisualTier currentTier() {
        VisualTier t = cachedTier;
        return t == null ? VisualTier.FULL : t;
    }

    /** 系统动画是否开启（读不到按开启）。 */
    public static boolean systemAnimationOn() {
        Boolean b = cachedSystemAnimOn;
        return b == null || b;
    }

    /** 动效三态（on/off/auto）的唯一读取口。 */
    public static String currentMotionMode() {
        return ServiceLocator.reduceMotionMode();
    }

    /** 动效三态的唯一写入口（写回 TokenStore，键名不变）。 */
    public static void setMotionMode(String mode) {
        ServiceLocator.INSTANCE.getTokenStore().setReduceMotion(mode);
    }

    /** 焦点动效参数：`mode` + 当前档位 + 系统动画。 */
    public static FocusMotion focusMotionFor(String mode) {
        return FocusMotionKt.focusMotion(mode, currentTier(), systemAnimationOn());
    }

    /** 内容入场时长（ms）；0 = 直出。 */
    public static long revealDurationFor(String mode) {
        MotionTier tier = MotionPolicy.INSTANCE.resolve(mode, currentTier(), systemAnimationOn());
        return tier == MotionTier.STATIC ? 0L : 150L;
    }
}