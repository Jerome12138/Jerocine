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
    /** prepared() 回调里 start 用的位置(0 起播时也要 start(0) 拉循环)。 */
    private long pendingStartPos;
    /** danmakuShown 回调计数(诊断: 第一条真实上屏?)。 */
    private int shownCount;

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
        // 同屏密度上限（低配投影仪软渲染画像, 见调研文档 §5）——注意 DFM 的 maximumLines 实为
        // 「同屏条数上限」(RetainerState.lines 是遍历到的同屏弹幕条数, 不是行号): 滚动 18 条, 顶/底各 6 条。
        // LITE(低配, 2026-12-25): 降密度 —— 滚动 10 / 顶底 3(软渲染逐帧画上千字吃 CPU)。
        boolean lite = com.jerocine.player.ui.JcVisual.currentTier()
                == com.jerocine.shell.motion.VisualTier.LITE;
        java.util.Map<Integer, Integer> maxLines = new java.util.HashMap<>();
        maxLines.put(BaseDanmaku.TYPE_SCROLL_RL, PlayerDanmuLogic.scrollMaxLines(lite));
        maxLines.put(BaseDanmaku.TYPE_FIX_TOP, PlayerDanmuLogic.fixMaxLines(lite));
        maxLines.put(BaseDanmaku.TYPE_FIX_BOTTOM, PlayerDanmuLogic.fixMaxLines(lite));
        ctx.setMaximumLines(maxLines);
        // 行间距(DFM setDanmakuMargin 的**真实语义**: next 行 top = 上一行 bottom + margin)。
        // 2026-12-25 真机教训: 曾把「显示区域」按屏高% 当 margin 传 → 3/4屏=270px 行距只装得下 4 行,
        // 超界又回落 topPos=allMarginTop 叠画 → 「从头到底四行 + 每行重叠」。区域改用 setAreaPercent 裁图层高。
        // 防重叠（2026-12-25）：固定开、不做配置项 —— 调慢速度后同屏时长变长，跑道排满时 DFM 会回落
        // 顶部叠画（用户报「很多弹幕会重叠」）。setOverlapping 注册 1019_Filter：willHit 的就直接不画。
        java.util.Map<Integer, Boolean> preventOverlap = new java.util.HashMap<>();
        preventOverlap.put(BaseDanmaku.TYPE_SCROLL_RL, true);
        preventOverlap.put(BaseDanmaku.TYPE_SCROLL_LR, true);
        preventOverlap.put(BaseDanmaku.TYPE_FIX_TOP, true);
        preventOverlap.put(BaseDanmaku.TYPE_FIX_BOTTOM, true);
        ctx.setOverlapping(preventOverlap); // 等价 preventOverlapping(map)
        ctx.setDanmakuMargin(Math.round(4 * density));
        // 关掉 DFM 的位图绘制缓存（2026-12-25，低配投影仪内存防线）:
        // DFM 默认给每条滚动弹幕建 ARGB_8888 位图缓存, 整集几千条 × 数十 KB 就是数百 MB 峰值。
        // 注：同日「点弹幕闪退」的真因是设置面板双 parent(见 PlayerDialogHelper 透明度行), 已修;
        // 当时归因为 LMK 是误判（dropbox 被系统禁用 + 进程死后 meminfo 查不到造成），本项保留
        // 但定性为内存防线——软渲染直接画文本, 关缓存对帧率影响远小于数百 MB 内存峰值。
        view.enableDanmakuDrawingCache(false);
        // 关键修复(2026-12-25 实机日志看得): 从未 setCallback —— DFM 的正式启动姿势是
        // prepared() 回调里 view.start(pos)。此前只靠 show()/seekTo 碰巧拉起循环:
        // 而 show()→showDanmakus 在 handler.mDanmakusVisible==true 时直接 return(新 handler 从
        // DanmakuView 继承了 mDanmakuVisible=true ⇒ show 永远 no-op) ⇒ 缓冲一暂停就再起不来。
        view.setCallback(new master.flame.danmaku.controller.DrawHandler.Callback() {
            @Override
            public void prepared() {
                android.util.Log.i("PlayerDanmu", "DFM prepared -> start(" + pendingStartPos + ")");
                view.start(pendingStartPos);
            }

            @Override
            public void updateTimer(master.flame.danmaku.danmaku.model.DanmakuTimer timer) {
            }

            @Override
            public void danmakuShown(master.flame.danmaku.danmaku.model.BaseDanmaku danmaku) {
                if (shownCount++ == 0) {
                    android.util.Log.i("PlayerDanmu", "first danmaku shown: " + danmaku.text);
                }
            }

            @Override
            public void drawingFinished() {
            }
        });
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
        // 内存防线（2026-12-25, 1.9GB 投影仪 LMK 实锤后的第二道保险）:
        // 超大集（>12000 条）按均匀采样裁剪 —— BaseDanmaku 对象图 + 解析临时对象在极端集上
        // 会叠加播放器自身缓冲挤占内存; 均匀采样观感无差异（密度减半）。
        // LITE 采样上限 6000(降对象图/内存峰值) / FULL 12000(2026-12-25 低配分档)
        int cap = PlayerDanmuLogic.sampleCap(com.jerocine.player.ui.JcVisual.currentTier()
                == com.jerocine.shell.motion.VisualTier.LITE);
        List<PlayerDanmuHelper.DanmuItem> feed = items;
        if (items != null && items.size() > cap) {
            feed = new java.util.ArrayList<>(cap);
            double step = (double) items.size() / cap;
            for (double i = 0; i < items.size(); i += step) {
                feed.add(items.get((int) i));
            }
        }
        // 重载（切集/换源/二次 setEpisode）必须 stop() 让 DFM 重建 handler/drawTask（2026-12-25 实测）:
        // prepare(Runnable) 在 drawTask != null 时直接跳过创建 —— 不重新 loadDanmakus,
        // 新 parser 永远不被 parse（日志实证：第二次 setEpisode 无 parse built）。
        // stopDraw() 会把 handler 置空 + quit，下次 prepare 会重建整套并重新 parse。
        pendingStartPos = Math.max(0L, startPosMs);
        if (prepared) {
            view.stop();
            prepared = false;
        }
        try {
            view.prepare(buildParser(feed), ctx);
            prepared = true;
        } catch (Exception e) {
            android.util.Log.w("PlayerDanmu", "danmaku prepare failed", e);
            return;
        }
        // 诊断(2026-12-25 真机无弹幕排查): 记录 prepare 后 DFM 状态 + 可见窗口时长
        android.util.Log.i("PlayerDanmu", "overlay setEpisode items="
                + (feed == null ? -1 : feed.size()) + " startPos=" + startPosMs
                + " enabled=" + enabled + " vis=" + view.getVisibility() + " shown=" + view.isShown()
                + " size=" + view.getWidth() + "x" + view.getHeight()
                + " isPrepared=" + view.isPrepared() + " paused=" + view.isPaused()
                + " maxDur=" + (ctx == null ? -1 : ctx.mDanmakuFactory.MAX_DANMAKU_DURATION));
        // 定位与启动交给 Callback.prepared() → view.start(pendingStartPos)；
        // 不再在这里 seekTo（start() 会清空旧消息，SEEK_POS 会被丢掉，还留 mInSeekingAction=true）
        clock.reset(startPosMs, SystemClock.elapsedRealtime());
        forceRebase = false;
        if (enabled) view.show();
        android.util.Log.i("PlayerDanmu", "overlay after show: isPaused=" + view.isPaused()
                + " t=" + view.getCurrentTime() + " isPrepared=" + view.isPrepared());
    }

    /** 播放器播放状态变化 → DFM 暂停/恢复跟随。 */
    public void onPlayingChanged(boolean playing) {
        if (view == null || !prepared) return;
        if (playing) {
            // 修正(2026-12-25): 此前调 showAndResumeDrawTask(null) → handler.mDanmakusVisible 已 true →
            // no-op ⇒ 缓冲暂停后 DFM 永远停在 paused(dfmT 冻结 50s 日志实锤)。resume() 才是解暂停。
            if (enabled) view.resume();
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

    /** 字号缩放（1.0 = 基准 20dp，2026-12-25 用户口径标准稍小）—— 即时生效。 */
    public void setTextScale(float scale) {
        if (ctx == null) return;
        ctx.setScaleTextSize(scale);
    }

    /**
     * 显示区域（占屏高 %，顶对齐）：**裁 DanmakuView 高度**实现。
     *
     * <p>DFM 的 setDanmakuMargin 是行间距不是区域（见构造器注释）；给它传 screenH*% 会把行距
     * 撑大 → 只装 4 行 + 超界叠画。裁高后 DFM 的 disp.height 变小（onLayout → notifyDispSizeChanged
     * → setSize），行数按现实高度自动排，且都在上部。
     */
    public void setAreaPercent(int pct) {
        if (view == null) return;
        int p = Math.max(10, Math.min(100, pct));
        android.view.ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp == null) return;
        int screenH = view.getResources().getDisplayMetrics().heightPixels;
        int target = Math.max(1, Math.round(screenH * (p / 100f)));
        if (lp.height != target) {
            lp.height = target;
            view.setLayoutParams(lp);
        }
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
        if (clock.needsSeek(playerPosMs, playing, now)) {
            view.seekTo(playerPosMs);
            android.util.Log.i("PlayerDanmu", "sync seekTo " + playerPosMs + " playing=" + playing);
        }
        // 诊断: 每 5s 打一行 DFM 状态(排查无弹幕/时间轴错位用)
        if ((tickCount++ % 10) == 0) {
            IDanmakus vis = view.getCurrentVisibleDanmakus();
            android.util.Log.i("PlayerDanmu", "tick pos=" + playerPosMs + " playing=" + playing
                    + " dfmT=" + view.getCurrentTime() + " paused=" + view.isPaused()
                    + " isPrepared=" + view.isPrepared() + " vis=" + view.getVisibility()
                    + " shown=" + view.isShown()
                    + " visibleN=" + (vis == null ? -1 : vis.size())
                    + " maxDur=" + (ctx == null ? -1 : ctx.mDanmakuFactory.MAX_DANMAKU_DURATION));
        }
    }

    /** 诊断用: sync 调用计数(每 10 次=5s 打一行状态日志)。 */
    private int tickCount;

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
        final float textSizePx = 20f * density; // 基准 20dp（2026-12-25 用户口径：标准稍小，原 22dp）
        return new BaseDanmakuParser() {
            @Override
            protected IDanmakus parse() {
                IDanmakus list = new Danmakus();
                if (items == null) return list;
                int seq = 0;
                for (PlayerDanmuHelper.DanmuItem it : items) {
                    // ⚠️ 必须用带 mContext 的重载（2026-12-25 真机日志实捶: parse built n=0）——
                    // 单参 createDanmaku(int) 用静态 sLastConfig（没人调过 → null）⇒ 每条都返回 null
                    // ⇒ parse 出 0 条 ⇒ 画面永远无弹幕。
                    BaseDanmaku d = mContext.mDanmakuFactory
                            .createDanmaku(PlayerDanmuLogic.dfmTypeOf(it.mode), mContext);
                    if (d == null) continue;
                    d.setTime(it.timeMs);
                    d.text = it.text;
                    d.textSize = textSizePx;
                    d.textColor = it.color;
                    d.textShadowColor = 0xFF000000;
                    d.flags = mContext.mGlobalFlagValues;
                    // ⚠️ 必须 setTimer（2026-12-25 真机日志实锤：visibleN 恒 0、danmakuShown 从未回调）:
                    // BaseDanmaku.isTimeOut() 在 mTimer == null 时直接返回 true → 渲染器消费者
                    // 第一条就 recycle + ACTION_CONTINUE，一条也画不出来。官方示例 parser 同此做法。
                    d.setTimer(mTimer);
                    // TreeSet 比较器 DanmakuUtils.compare 同 time → 比 index → 再比 hashCode(DFM 自带 bug,
                    // a.hashCode()-a.hashCode() 恒 0) —— index 都为 0 时同时间弹幕被当重复全部丢弃
                    // （实测 12001 条 → 只剩 2764 = 去重后时间戳数）。逐条赋唯一 index 保住密度。
                    d.index = seq++;
                    list.addItem(d);
                }
                android.util.Log.i("PlayerDanmu", "parse built n=" + list.size());
                return list;
            }
        };
    }
}
