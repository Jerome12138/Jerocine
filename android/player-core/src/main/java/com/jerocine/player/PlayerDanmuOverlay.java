package com.jerocine.player;

import android.os.SystemClock;
import android.view.View;

import java.util.List;

import master.flame.danmaku.danmaku.model.BaseDanmaku;
import master.flame.danmaku.danmaku.model.IDanmakus;
import master.flame.danmaku.danmaku.model.IDisplayer;
import master.flame.danmaku.danmaku.model.android.DanmakuContext;
import master.flame.danmaku.danmaku.model.android.Danmakus;
import master.flame.danmaku.danmaku.parser.BaseDanmakuParser;
import master.flame.danmaku.ui.widget.DanmakuView;

/**
 * 弹幕渲染封装（2026-12-25 M1）—— 把 DFM 的 DanmakuView/DanmakuContext 收口在一个类里,
 * PlayerActivity 不直接触碰 DFM 类型。
 *
 * <p>数据模式 = <b>整集一次灌入</b>（自定义 parser 返回整集 Danmakus, 时间轴/轨道分配/防重叠
 * 全部由 DFM 托管），而不是逐条 addDanmaku（几千次主线程调用会卡）。
 *
 * <p>播放器联动口径（对齐 web 端 useDanmaku 的插件托管行为）：
 * <ul>
 *   <li>暂停跟随：onIsPlayingChanged → pause/resume；</li>
 *   <li>seek 校准：500ms tick 用 {@link DanmuClock} 估漂移, 超 1.2s 才 seekTo（防频闪）；
 *       seekTo 自带清屏, 天然满足「seek 不补发」; </li>
 *   <li>倍速变化：重锚点, 交给下一轮 tick 校准（不立刻清屏）; </li>
 *   <li>切集/切源：PlayerActivity 的 updateTitleForCurrent 钩子触发数据层重拉,
 *       回调到 setEpisode 重建（prepare 覆盖旧 task = 清屏）。</li>
 * </ul>
 */
public final class PlayerDanmuOverlay {

    private final DanmakuView view;
    private final DanmakuContext ctx;
    private final DanmuClock clock = new DanmuClock();
    private boolean enabled = true;
    private boolean prepared;
    private boolean forceRebase;

    public PlayerDanmuOverlay(DanmakuView view) {
        this.view = view;
        if (view == null) {
            this.ctx = null;
            return;
        }
        this.ctx = DanmakuContext.create();
        float density = view.getResources().getDisplayMetrics().density;
        ctx.setDanmakuStyle(IDisplayer.DANMAKU_STYLE_STROKEN, 2.5f * density)
                .setDuplicateMergingEnabled(false);
        // 同屏密度上限（低配投影仪软渲染画像, 见调研文档 §5）: 滚动 18 行, 顶部/底部各 6 行
        java.util.Map<Integer, Integer> maxLines = new java.util.HashMap<>();
        maxLines.put(BaseDanmaku.TYPE_SCROLL_RL, 18);
        maxLines.put(BaseDanmaku.TYPE_FIX_TOP, 6);
        maxLines.put(BaseDanmaku.TYPE_FIX_BOTTOM, 6);
        ctx.setMaximumLines(maxLines);
        view.setVisibility(View.GONE); // 装配期隐藏, 开关态由 setEnabled 决定
    }

    /** 弹幕总开关（控制条按钮）：开=显示图层, 关=彻底隐藏（不拉不渲染）。 */
    public void setEnabled(boolean on) {
        enabled = on;
        if (view == null) return;
        if (on) {
            view.setVisibility(View.VISIBLE);
            if (prepared) view.show();
        } else {
            view.hide();
            view.setVisibility(View.GONE);
        }
    }

    /** 整集灌入（换集/切源后重拉回调）：prepare 覆盖旧 task = 清屏; startPos 换算 DFM 时间轴。 */
    public void setEpisode(List<PlayerDanmuHelper.DanmuItem> items, long startPosMs) {
        if (view == null) return;
        try {
            view.prepare(buildParser(items), ctx);
            prepared = true;
        } catch (Exception e) {
            android.util.Log.w("PlayerDanmu", "danmaku prepare failed", e);
            return;
        }
        if (startPosMs > 0) view.seekTo(startPosMs);
        clock.reset(startPosMs, SystemClock.elapsedRealtime());
        forceRebase = false;
        if (enabled) view.show();
    }

    /** 播放器播放状态变化 → DFM 暂停/恢复跟随。 */
    public void onPlayingChanged(boolean playing) {
        if (view == null || !prepared) return;
        if (playing) {
            if (enabled) view.showAndResumeDrawTask(null);
        } else {
            view.pause();
        }
    }

    // ==================== 设置面板应用接口（2026-12-25 M3） ====================

    /** 透明度（0-1）—— 即时生效。 */
    public void setOpacity(float alpha01) {
        if (ctx == null) return;
        ctx.setDanmakuTransparency(alpha01);
    }

    /** 字号缩放（1.0 = 基准 28dp）—— 即时生效。 */
    public void setTextScale(float scale) {
        if (ctx == null) return;
        ctx.setScaleTextSize(scale);
    }

    /** 显示区域 —— 底部预留像素（0 = 满屏）。 */
    public void setBottomMarginPx(int px) {
        if (ctx == null) return;
        ctx.setDanmakuMargin(px);
    }

    /** 滚动速度系数（&lt;1 慢 / &gt;1 快）。 */
    public void setSpeedFactor(float factor) {
        if (ctx == null) return;
        ctx.setScrollSpeedFactor(factor);
    }

    /** 倍速变化：只重锚点, 漂移交给下一轮 tick 校准。 */
    public void rebase() {
        forceRebase = true;
    }

    /** 500ms tick：播放中估漂移, 超阈值 seekTo 校准（清屏 + 时间轴对齐）。 */
    public void sync(long playerPosMs, boolean playing) {
        if (view == null || !prepared) return;
        long now = SystemClock.elapsedRealtime();
        if (forceRebase) {
            forceRebase = false;
            clock.reset(playerPosMs, now);
            return;
        }
        if (clock.needsSeek(playerPosMs, playing, now)) view.seekTo(playerPosMs);
    }

    /** Activity 销毁。 */
    public void release() {
        if (view == null) return;
        try {
            view.release();
        } catch (Exception ignore) {
        }
    }

    // ============================ 整集 parser ============================

    private BaseDanmakuParser buildParser(List<PlayerDanmuHelper.DanmuItem> items) {
        final float density = view.getResources().getDisplayMetrics().density;
        final float textSizePx = 28f * density; // ≈28dp, TV 1080p 下约占屏高 5%
        return new BaseDanmakuParser() {
            @Override
            protected IDanmakus parse() {
                IDanmakus list = new Danmakus();
                if (items == null) return list;
                for (PlayerDanmuHelper.DanmuItem it : items) {
                    BaseDanmaku d = mContext.mDanmakuFactory
                            .createDanmaku(PlayerDanmuLogic.dfmTypeOf(it.mode));
                    if (d == null) continue;
                    d.setTime(it.timeMs);
                    d.text = it.text;
                    d.textSize = textSizePx;
                    d.textColor = it.color;
                    d.textShadowColor = 0xFF000000;
                    d.flags = mContext.mGlobalFlagValues;
                    list.addItem(d);
                }
                return list;
            }
        };
    }
}
