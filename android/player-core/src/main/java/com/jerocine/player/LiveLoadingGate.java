package com.jerocine.player;

/**
 * 直播页「全屏加载层」的显隐闸门（2026-12-15，第二次修）。
 *
 * ## 为什么要有这个类
 *
 * 这块前两轮各改过一次，都是同一个错误的两面：
 *
 * - 第一版：目录解析完就收加载层 → **拉流/解码期间的等待没有任何提示**（纯黑屏）；
 * - 第二版：改到「真正可播才收」→ 但**播放出错时没人收**，加载层永远盖着屏幕，
 *   用户看到的是「一直 loading，然后弹个错误码」。
 *
 * 根因不是时机判断写错，而是「谁负责收」散落在五六个地方（目录成功、切台、
 * BUFFERING、READY、错误、超时），漏一个就再也收不回来。这里把它收成一个状态闸门：
 * **任何一条"播放器已接手"或"已经失败"的事件都必须收**，且收的动作幂等。
 *
 * 纯逻辑、不碰 Android 视图，因此可以单测把事件序列钉住
 * （见 `LiveLoadingGateTest`：目录就绪不收、BUFFERING 收、READY 收、**出错必收**）。
 */
public final class LiveLoadingGate {

    private boolean showing;

    /** 展示加载层（幂等）。 */
    public void show() {
        showing = true;
    }

    /**
     * 收掉加载层（幂等）。
     *
     * @return true 表示这次调用**确实**改变了状态（调用方据此决定是否要做 UI 更新）
     */
    public boolean hide() {
        boolean was = showing;
        showing = false;
        return was;
    }

    public boolean isShowing() {
        return showing;
    }

    /**
     * 播放状态变化。传 Media3 的 `Player.STATE_*`。
     *
     * BUFFERING / READY 都算「播放器已经接手」：从这一刻起等待由播放器自己的
     * buffer spinner 表达，全屏加载层该退场了（否则会盖住画面）。
     */
    public boolean onPlaybackState(int state) {
        if (state == STATE_BUFFERING || state == STATE_READY) return hide();
        return false;
    }

    /**
     * 播放出错：**必收**。
     *
     * 出错之后画面不会再来，若还留着全屏加载层，用户看到的就是
     * 「永远在加载」+ 一条被盖住的错误提示。自愈逻辑（behind-live 重定位、
     * 咪咕重签、FLV 重连）会重新 prepare 并再次走 BUFFERING，那时再由
     * buffer spinner 表达等待，不需要全屏层回来。
     */
    public boolean onError() {
        return hide();
    }

    // Media3 的常量在此显式镜像一份：本类不 import Media3，避免纯 JVM 单测
    // 为了两个整数去加载 Android 运行时。
    private static final int STATE_BUFFERING = 2;
    private static final int STATE_READY = 3;
}