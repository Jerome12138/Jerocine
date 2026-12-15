package com.jerocine.player;

/**
 * 「加载中」必须**一定有终点**的守卫（2026-12-15）。
 *
 * ## 为什么要有这个类（范例）
 *
 * 这一批用户报的三个现象其实是同一类缺陷：
 *
 * 1. 直播「一直 loading，然后弹错误码 2000」—— 加载层在**没人收**的情况下盖着屏幕；
 * 2. 直播「正在进入直播…」消失后又出现一个**没有文字的转圈** —— 全屏层收了，
 *    但播放器自己的缓冲圈在**永远到不了 READY** 的流上一直转；
 * 3. 详情页「准备中」转圈几乎看不到 —— 反过来，是**开得太短**就结束了。
 *
 * 前两个的共同点：**加载 UI 的生命周期没有终点约束**，只靠「成功 / 出错」两条事件收场。
 * 而真实世界里还有第三种结局 —— **它就是不来了**（上游拒绝、网络半死、流永远 buffer）。
 * 那时没有任何事件会触发，UI 就永远停在"加载中"。
 *
 * 所以定一条规矩（本项目长期有效）：
 *
 * > **任何"加载中"UI 都必须有第三条出路：超时。**
 * > 超时不是"继续等"，而是**收掉 UI + 给出可操作的下一步提示**。
 *
 * 本类只做判定，不碰 Android 类型，因此可以单测把边界钉住（见 `LoadDeadlineTest`）。
 *
 * ## 用法
 *
 * <pre>
 *   deadline.start(nowMs);              // 展示加载 UI 时
 *   deadline.cancel();                  // 加载 UI 被别的路径收掉时（成功/出错/切台）
 *   // 到点回调里：
 *   if (deadline.expired(nowMs, stillLoading)) { hide(); 提示用户下一步; }
 * </pre>
 *
 * `expired` 会**一次性**消费掉这次计时：同一个 window 只会报一次超时，避免用户被提示刷屏。
 */
public final class LoadDeadline {

    private final long timeoutMs;
    /** 计时起点（-1 = 当前没有在计时） */
    private long startedAtMs = -1;
    /** 本次 window 是否已经报过超时 */
    private boolean reported;

    public LoadDeadline(long timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    /** 开始一次新的计时（重复调用会重置，用于"切台重新加载"）。 */
    public void start(long nowMs) {
        startedAtMs = nowMs;
        reported = false;
    }

    /** 取消计时（加载 UI 已被成功/出错路径收掉）。 */
    public void cancel() {
        startedAtMs = -1;
        reported = false;
    }

    public boolean isRunning() {
        return startedAtMs >= 0;
    }

    /**
     * 是否已经超时且**加载 UI 仍然在显示**。
     *
     * @param nowMs        当前时刻
     * @param stillLoading 加载 UI 此刻是否仍在显示（由持有者判断，本类不猜）
     * @return true 表示调用方应当**收掉加载 UI 并给出提示**；同一 window 只返回一次 true
     */
    public boolean expired(long nowMs, boolean stillLoading) {
        if (startedAtMs < 0 || reported) return false;
        if (!stillLoading) {
            // UI 已经被别的路径收掉了：这不是超时，直接结束计时
            cancel();
            return false;
        }
        if (nowMs - startedAtMs < timeoutMs) return false;
        reported = true;
        startedAtMs = -1;
        return true;
    }
}