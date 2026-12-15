package com.jerocine.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import com.jerocine.tv.NativeShellActivity;

/**
 * 唯一 launcher Activity。
 *
 * 本类只做一件事：把启动意图**透明转发**给原生壳，保证桌面图标的启动路径稳定
 * （launcher 声明留在这里，外部 deep link 的 extras 照旧透传）。
 * 设备能力差异由原生壳内部的 `VisualTierResolver` 分 LITE/FULL 两档处理。
 *
 * 无 UI：用户看到的第一帧就是原生壳的启动画面。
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