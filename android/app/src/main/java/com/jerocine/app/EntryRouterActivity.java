package com.jerocine.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import com.jerocine.tv.NativeShellActivity;

/**
 * 唯一 launcher Activity。
 *
 * 2026-12-14：**Web 壳已删除**，本类不再做任何路由选择 —— 它现在只是一层
 * 「无 UI 的透明转发页」，保证桌面图标的启动路径不变（launcher 声明留在这里，
 * 外部 deep link 的 extras 也照旧透传给原生壳）。
 *
 * 曾经承担的三件事，现状：
 * - <b>设备能力探针</b>（SDK/WebView/内存三阈值 → WEB/NATIVE）：随 Web 壳一并删除。
 *   低配设备现在由原生壳内部的 `VisualTierResolver` 分 LITE/FULL 两档，
 *   不再需要「换一个壳」这种更重的降级手段。
 * - <b>用户壳选择</b>（auto/web/native）：只剩一个壳，选择项已无意义。
 * - <b>远端壳策略</b>（ShellPolicy / nativePercent 灰度）：同上。
 *
 * 设计为无 UI 的透明转发页：用户看到的第一帧就是原生壳的启动画面。
 */
public class EntryRouterActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Intent intent = new Intent(this, NativeShellActivity.class);
        // 保留可能的 extras（外部 deep link 传入的参数）
        if (getIntent().getExtras() != null) {
            intent.putExtras(getIntent().getExtras());
        }
        startActivity(intent);
        finish();
        // 取消转场动画，让路由器页→壳页的切换无感知
        overridePendingTransition(0, 0);
    }
}