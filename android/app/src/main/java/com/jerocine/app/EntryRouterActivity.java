package com.jerocine.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import com.jerocine.tv.NativeShellActivity;
// DeviceProbe 2026-10-12 起与 EntryRouterActivity 同处宿主 :app（com.jerocine.app），无需 import。

/**
 * 单包合并后的唯一 launcher Activity。
 *
 * 职责: 启动时根据"用户选择 + 设备能力探针"决定走哪个壳, 然后立即转发并 finish 自己。
 * - 用户在设置里选了 web/native → 尊重用户选择
 * - auto(默认) → DeviceProbe 判定: SDK>=24 + WebView>=61 + 内存>=2GB → WebShell, 否则 NativeShell
 *   (WebView 61 门槛 2026-10-15 随 web 低版本兼容打包从 87 降下来)
 *
 * 设计为无 UI 的透明转发页: theme 用 AppTheme.NoActionBarLaunch(与 WebShell 同主题),
 * 用户看到的第一帧就是目标壳的启动画面, 感知不到中间有个路由器。
 */
public class EntryRouterActivity extends Activity {

    /**
     * 按壳策略路由（M4 Task 24）。
     *
     * 等待语义：本地已有策略（时间戳存在）→ 立即决策、不等待；
     * 从未拉过策略 → 最多等 [SHELL_POLICY_WAIT_MS]，超时用默认 auto/0 继续启动。
     * 远端拉取由 JerocineApp 负责（下一刀），此处 fetched 恒为 null。
     */
    private DeviceProbe.ShellTarget routeByShellPolicy(DeviceProbe.ShellTarget fallback) {
        android.content.SharedPreferences sp =
                getSharedPreferences(com.jerocine.shell.settings.ShellPrefs.NAME, MODE_PRIVATE);
        com.jerocine.shell.platform.KeyValueStore store =
                new com.jerocine.shell.platform.SharedPrefsStore(sp);
        com.jerocine.shell.router.ShellPolicy cached =
                com.jerocine.shell.router.ShellPolicyStore.INSTANCE.load(store);
        boolean hasLocal = sp.contains(com.jerocine.shell.settings.ShellPrefs.KEY_SHELL_POLICY_TS);

        com.jerocine.shell.router.ShellPolicy fetched = null;
        if (!hasLocal) {
            // 本轮未接远端拉取（下一刀）：最多等 SHELL_POLICY_WAIT_MS，超时即 null
            fetched = waitForRemotePolicy(com.jerocine.shell.router.ShellRoutingKt.SHELL_POLICY_WAIT_MS);
        }

        String userMode = "auto";
        boolean canWeb = fallback == DeviceProbe.ShellTarget.WEB;
        com.jerocine.shell.router.RouteDecision decision =
                com.jerocine.shell.router.ShellRouting.INSTANCE.decideWithFallback(
                        userMode, canWeb, hasLocal ? cached : null, fetched, "install");
        return decision.getRoute() == com.jerocine.shell.router.ShellRoute.WEB
                ? DeviceProbe.ShellTarget.WEB
                : DeviceProbe.ShellTarget.NATIVE;
    }

    /** 占位：远端拉取未接（下一刀 JerocineApp）。超时返回 null。 */
    private com.jerocine.shell.router.ShellPolicy waitForRemotePolicy(long waitMs) {
        return null;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        DeviceProbe.ShellTarget target = DeviceProbe.resolve(this);
        // M4 Task 24：优先按壳策略路由；任何异常/超时都落回 DeviceProbe 既有结果（启动卡死比走错壳严重）
        try {
            target = routeByShellPolicy(target);
        } catch (Throwable ignored) {
            // 读策略/算分桶/判定设备任一处抛异常 -> 保持 DeviceProbe 结果
        }

        Intent intent;
        if (target == DeviceProbe.ShellTarget.WEB) {
            intent = new Intent(this, WebShellActivity.class);
        } else {
            intent = new Intent(this, NativeShellActivity.class);
        }
        // 保留可能的 extras(如外部 deep link 传入的参数)
        if (getIntent().getExtras() != null) {
            intent.putExtras(getIntent().getExtras());
        }
        startActivity(intent);
        finish();
        // 取消转场动画, 让路由器页→壳页的切换无感知
        overridePendingTransition(0, 0);
    }
}
