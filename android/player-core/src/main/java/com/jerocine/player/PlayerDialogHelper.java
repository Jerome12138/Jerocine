package com.jerocine.player;

import android.content.Context;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import androidx.media3.common.PlaybackParameters;
import androidx.media3.ui.PlayerView;

import org.json.JSONObject;

/**
 * 播放器各类弹窗 — 倍速 / 选集 / 切源 / 跳过设置 / 播放控制菜单.
 *
 * 依赖 {@link PlayerSession}(状态)与 Host(上下文/提示/退出/视图访问),
 * 与其它 helper 无互相引用.
 */
public class PlayerDialogHelper {

    static final float[] SPEEDS = {0.5f, 1.0f, 1.3f, 1.5f, 2.0f, 3.0f};
    static final String[] SPEED_LABELS = {"0.5×", "1.0×", "1.3×", "1.5×", "2.0×", "3.0×"};

    private final PlayerSession session;

    private int speedIndex = 1;
    private boolean ctlBtnsBound = false;

    public PlayerDialogHelper(PlayerSession session) {
        this.session = session;
    }

    private Context ctx() {
        return session.host().context();
    }

    // ============================ 倍速 ============================

    void showSpeedDialog() {
        com.jerocine.player.ui.JcDialog.list(ctx())
                .title("播放速度")
                .items(SPEED_LABELS)
                .checkable(true)
                .checkedIndex(speedIndex)
                .onItemClick((d, i) -> {
                    speedIndex = i;
                    if (session.player != null) {
                        session.player.setPlaybackParameters(new PlaybackParameters(SPEEDS[i]));
                    }
                    session.host().renderSpeedText(SPEED_LABELS[i]);
                    session.host().renderSpeedDot(Math.abs(SPEEDS[i] - 1f) > 0.001f);
                    session.host().showCenterToast("速度 " + SPEED_LABELS[i], 800);
                    d.dismiss();
                })
                .show();
    }

    // ============================ 控制面板按钮 ============================

    /**
     * 绑定进度条下方自定义按钮(面板每次显示时调, 幂等).
     * 已无单独播放/暂停键 — 进度条获焦时按确认键即播暂(见 PlayerKeyEventHelper).
     */
    void bindControlButtons() {
        if (ctlBtnsBound) return;
        PlayerView pv = session.host().playerView();
        if (pv == null) return;
        Button prev = pv.findViewById(R.id.btn_prev);
        Button next = pv.findViewById(R.id.btn_next);
        Button speed = pv.findViewById(R.id.btn_speed);
        Button episodes = pv.findViewById(R.id.btn_episodes);
        Button source = pv.findViewById(R.id.btn_source);
        Button skip = pv.findViewById(R.id.btn_skip);
        Button close = pv.findViewById(R.id.btn_close);
        Button adFilter = pv.findViewById(R.id.btn_ad_filter);
        Button localToggle = pv.findViewById(R.id.btn_local_toggle);
        Button danmu = pv.findViewById(R.id.btn_danmu);
        if (close == null) return;

        boolean multi = session.sourceList.size() >= 2;
        boolean playlist = session.player != null && session.player.getMediaItemCount() > 1;
        if (prev != null) {
            prev.setVisibility(playlist ? View.VISIBLE : View.GONE);
            prev.setOnClickListener(b -> {
                if (session.player != null) session.player.seekToPreviousMediaItem();
            });
        }
        if (next != null) {
            next.setVisibility(playlist ? View.VISIBLE : View.GONE);
            next.setOnClickListener(b -> {
                if (session.player != null) session.player.seekToNextMediaItem();
            });
        }
        if (speed != null) speed.setOnClickListener(b -> showSpeedDialog());
        if (episodes != null) episodes.setOnClickListener(b -> showEpisodeDialog());
        if (source != null) {
            source.setVisibility(multi ? View.VISIBLE : View.GONE);
            source.setOnClickListener(b -> showSourceDialog());
        }
        if (skip != null) skip.setOnClickListener(b -> {
            // 与弹幕按钮同款交互(2026-12-25): 关→一下就开; 开→弹设置面板(面板内 Switch 可关)
            if (!session.skipEnabled) {
                if (session.skipIntroMs <= 0 && session.skipOutroMs <= 0) {
                    // 没配置过秒数就落默认值, 避免"开着却 0/0 不跳"
                    session.skipIntroMs = PlayerSkipHelper.DEFAULT_SKIP_INTRO_MS;
                    session.skipOutroMs = PlayerSkipHelper.DEFAULT_SKIP_OUTRO_MS;
                }
                session.skipEnabled = true;
                session.host().renderSkipDot(true);
                session.host().showCenterToast("跳过已开启", 1000);
                emitSkipChanged();
            } else {
                showSkipSettingsDialog();
            }
        });
        if (adFilter != null) adFilter.setOnClickListener(b -> session.host().toggleAdFilter());
        if (localToggle != null) localToggle.setOnClickListener(b -> session.host().toggleLocalOnline());
        if (danmu != null) danmu.setOnClickListener(b -> session.host().onDanmuButtonClicked());
        close.setOnClickListener(b -> session.host().finishPlayer());
        ctlBtnsBound = true;
    }
    // ============================ 切源 ============================

    /** 当前打开的切源弹窗（源表刷新 / 测速完成后就地 update，不关窗重建） */
    private com.jerocine.player.ui.JcDialog.ListHandle sourceDialog;
    /** 切源列表当前显示序 → 源下标（每次构行同步更新；session.sourceList 本身不重排） */
    private int[] sourceDisplayOrder = new int[0];

    /** 切换源(仅多源模式) — 保留当前集数 + 播放进度；打开即后台刷新全量源（2026-12-18）. */
    void showSourceDialog() {
        if (session.sourceList.size() < 2) {
            session.host().showCenterToast("仅一个源, 无需切换", 1500);
            return;
        }
        final int curEp = session.player != null ? session.player.getCurrentMediaItemIndex() : 0;
        final long curPos = session.player != null ? session.player.getCurrentPosition() : 0L;
        java.util.List<com.jerocine.player.ui.JcDialogItem> rows = buildSourceRows(curEp);
        final int checked = SourceDisplayOrder.displayIndexOf(
                sourceDisplayOrder, session.currentSourceIndex);
        sourceDialog = com.jerocine.player.ui.JcDialog.list(ctx())
                .title("切换播放源")
                .items(rows)
                .checkable(true)
                .checkedIndex(checked)
                // 「测速」按钮（2026-12-24 用户要求：标题栏右侧）：点下去开始一轮测速（绕过节流）；
                // 标题栏按钮不关弹窗，测速完成时 onSourcesUpdated 就地刷新排序与耗时。
                .headerAction("测速", () -> {
                    if (session.sourceProbeRequester != null) {
                        session.sourceProbeRequester.run();
                    }
                })
                .onItemClick((d, w) -> {
                    // w = 显示序位置 → 换算回源表原序下标
                    if (w < 0 || w >= sourceDisplayOrder.length) return;
                    final int srcIdx = sourceDisplayOrder[w];
                    if (srcIdx == session.currentSourceIndex) {
                        d.dismiss();
                        return;
                    }
                    // 用户显式选源(buffer-perf 规格 D⑧): 置位后源测速自动切换永久让位
                    session.sourceManuallyPicked = true;
                    // 手动切源: 放行兜底档(strictAuto=false) —— 用户显式选择, 对不上也给最接近的一集
                    PlaybackTarget target = PlaybackTarget.switchSourceAligned(
                            srcIdx, curEp, curPos,
                            session.sourceList.get(session.currentSourceIndex).titles,
                            session.sourceList.get(srcIdx).titles, false);
                    session.currentSourceIndex = target.sourceIndex;
                    session.loadSourceIntoPlayer(
                            target.sourceIndex, target.episodeIndex, target.positionMs);
                    session.host().showCenterToast("已切到「" + session.sourceList.get(srcIdx).name
                            + "」 (从 " + (target.positionMs / 1000) + "s 续播)", 2000);
                    d.dismiss();
                })
                .showList();
        // 每次打开切源弹窗 → 后台刷新全量源（先显示旧/缓存数据，回来了再就地刷新）
        if (session.sourcesRefreshRequester != null) {
            session.sourcesRefreshRequester.run();
        }
    }

    /**
     * 按当前源表 + 测速结果构建显示行（同时刷新 sourceDisplayOrder 映射）。
     * 排序：测速成功按耗时升序在前，未测居中，测速失败最后；并列保持源表原序。
     */
    private java.util.List<com.jerocine.player.ui.JcDialogItem> buildSourceRows(int curEp) {
        int n = session.sourceList.size();
        String[] ids = new String[n];
        for (int i = 0; i < n; i++) ids[i] = session.sourceList.get(i).id;
        sourceDisplayOrder = SourceDisplayOrder.order(ids, session.speedById);
        java.util.List<com.jerocine.player.ui.JcDialogItem> rows = new java.util.ArrayList<>(n);
        for (int pos = 0; pos < n; pos++) {
            int srcIdx = sourceDisplayOrder[pos];
            PlayerSession.SourceData s = session.sourceList.get(srcIdx);
            // 当前集在该源有已下载副本 → 右侧灰色标签(当前源看本地副本表, 别源看 otherSource 表);
            // tag 传 null = 不显示不占位(JcDialog 统一行自管)
            rows.add(new com.jerocine.player.ui.JcDialogItem(sourceRowText(s),
                    session.isEpisodeDownloadedOnSource(curEp, srcIdx)
                            ? PlayerModes.downloadedSourceTag() : null));
        }
        return rows;
    }

    /** 一行源的文案：名称(集数) + 测速结果（未测/已测/失败）. */
    private String sourceRowText(PlayerSession.SourceData s) {
        StringBuilder sb = new StringBuilder();
        sb.append(s.name).append(" (").append(s.urls.size()).append(" 集)");
        java.util.Map<String, SourceSpeedRanker.Result> byId = session.speedById;
        SourceSpeedRanker.Result r = byId == null ? null : byId.get(s.id);
        if (r == null) {
            sb.append("  · 未测");
        } else if (r.ok) {
            sb.append("  · ").append(r.elapsedMs).append("ms");
        } else {
            sb.append("  · 测速失败");
        }
        return sb.toString();
    }

    /**
     * 源表 / 测速结果更新了：切源弹窗开着就就地 update（不 dismiss 重建，防闪烁）；
     * 关着就只刷新「换源」按钮可见性。
     */
    void onSourcesUpdated() {
        refreshSourceButtonVisibility();
        if (sourceDialog == null || !sourceDialog.isShowing()) return;
        int curEp = session.player != null ? session.player.getCurrentMediaItemIndex() : 0;
        java.util.List<com.jerocine.player.ui.JcDialogItem> rows = buildSourceRows(curEp);
        int checked = SourceDisplayOrder.displayIndexOf(
                sourceDisplayOrder, session.currentSourceIndex);
        sourceDialog.update("切换播放源", rows, checked);
        sourceDialog.setSelection(checked);
    }

    /**
     * 源表从「只有当前源」变成全量后刷新「换源」按钮可见性（2026-12-18）。
     *
     * <p>为什么必须有：bindControlButtons 只在首次绑定时设一次按钮可见性
     * （ctlBtnsBound 守卫）；而启动时全量源是**异步**抹回来的（无文件缓存），首次绑定
     * 时 sourceList 往往只有 1 个源 ⇒ 「换源」按钮隐藏；不补这一步就永远不出现。
     */
    private void refreshSourceButtonVisibility() {
        if (session.localPlayback || session.isSingleLocalPlaylist()) return; // 本地/单集：hideOnlineControls 已藏
        PlayerView pv = session.host().playerView();
        if (pv == null) return;
        Button source = pv.findViewById(R.id.btn_source);
        if (source != null) {
            source.setVisibility(session.sourceList.size() >= 2 ? View.VISIBLE : View.GONE);
        }
    }

    // ============================ 选集 ============================

    /**
     * 选集（2026-12-18 改版）：不再先弹「范围列表」二级菜单——
     * 直接弹该范围的集列表，上方标题就是「第 X-Y 集 / 共 N 集」；
     * 打开时自动聚焦当前集所在范围；**单击左右键**切到上/下一段范围。
     */
    void showEpisodeDialog() {
        if (session.playlistTitles == null || session.playlistTitles.size() < 2) {
            session.host().showCenterToast("仅一集, 无需选择", 1500);
            return;
        }
        int total = session.playlistTitles.size();
        int cur = session.player != null ? session.player.getCurrentMediaItemIndex() : 0;
        showEpisodeSegment(com.jerocine.shell.epid.EpisodeSegments.checkedSegment(cur), cur, total);
    }

    /** 展示一段范围 [start,end) 的集供选择（上方标题即范围；左右键切段，就地刷新不重建）. */
    private void showEpisodeSegment(int segIndex, int cur, int total) {
        final int segCount = com.jerocine.shell.epid.EpisodeSegments.count(total);
        if (segCount <= 0) return;
        final int seg = Math.max(0, Math.min(segIndex, segCount - 1));
        final int[] curSeg = {seg};
        final int start = com.jerocine.shell.epid.EpisodeSegments.startOf(seg);
        final int end = com.jerocine.shell.epid.EpisodeSegments.endOf(seg, total);
        episodeDialog = com.jerocine.player.ui.JcDialog.list(ctx())
                .title(episodeTitle(seg, total, segCount))
                .items(buildEpisodeRows(start, end, cur))
                .checkable(true)
                .checkedIndex(episodeChecked(start, end, cur))
                // 单击左右键 → 切到上/下一段范围；同一弹窗就地 update（防闪烁），边界处只吃掉按键
                .onListKey((v, keyCode, event) -> {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    int delta = keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -1
                            : keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
                    if (delta == 0) return false;
                    int next = curSeg[0] + delta;
                    if (next < 0 || next >= segCount) return true;
                    curSeg[0] = next;
                    final int ns = com.jerocine.shell.epid.EpisodeSegments.startOf(next);
                    final int ne = com.jerocine.shell.epid.EpisodeSegments.endOf(next, total);
                    if (episodeDialog == null) return true;
                    int nchecked = episodeChecked(ns, ne, cur);
                    episodeDialog.update(episodeTitle(next, total, segCount),
                            buildEpisodeRows(ns, ne, cur), nchecked);
                    episodeDialog.setSelection(nchecked);
                    return true;
                })
                .onItemClick((d, w) -> {
                    final int segStart = com.jerocine.shell.epid.EpisodeSegments.startOf(curSeg[0]);
                    PlaybackTarget target = PlaybackTarget.selectEpisode(
                            session.currentSourceIndex, segStart + w, session.playlistTitles.size());
                    if (session.player != null) {
                        session.markEpisodeSwitching();
                        session.player.seekTo(target.episodeIndex, target.positionMs);
                    }
                    d.dismiss();
                })
                .showList();
    }

    /** 选集弹窗当前句柄（左右切范围时在同一弹窗内 update，不再 dismiss 重建） */
    private com.jerocine.player.ui.JcDialog.ListHandle episodeDialog;

    /** 选集弹窗标题：范围 + 总集数 + 切范围提示。 */
    private static String episodeTitle(int seg, int total, int segCount) {
        int start = com.jerocine.shell.epid.EpisodeSegments.startOf(seg);
        int end = com.jerocine.shell.epid.EpisodeSegments.endOf(seg, total);
        String rangeHint = segCount > 1 ? "（左右键切范围）" : "";
        return "选集 第 " + (start + 1) + "-" + end + " 集 / 共 " + total + " 集" + rangeHint;
    }

    /** 一段范围的集列表行（已下载集带灰色标签）。 */
    private java.util.List<com.jerocine.player.ui.JcDialogItem> buildEpisodeRows(
            int start, int end, int cur) {
        java.util.List<com.jerocine.player.ui.JcDialogItem> rows = new java.util.ArrayList<>();
        for (int i = start; i < end; i++) {
            // 当前集已下载 → 右侧灰色标签; tag 传 null = 不显示不占位
            rows.add(new com.jerocine.player.ui.JcDialogItem(session.playlistTitles.get(i),
                    session.isLocalEpisode(i) ? PlayerModes.downloadedEpisodeTag() : null));
        }
        return rows;
    }

    /** 当前集在本段→高亮它；不在本段→首项（焦点落点）。 */
    private static int episodeChecked(int start, int end, int cur) {
        return (cur >= start && cur < end) ? cur - start : 0;
    }

    // ============================ 跳过片头/片尾 ============================

    /** 跳过参数变化 → 通知壳层回写账号(跨设备记忆). 关闭时记 0/0(=不跳). */
    private void emitSkipChanged() {
        try {
            JSONObject p = new JSONObject();
            p.put("filmId", session.host().filmId());
            p.put("intro", session.skipEnabled ? session.skipIntroMs / 1000 : 0);
            p.put("outro", session.skipEnabled ? session.skipOutroMs / 1000 : 0);
            session.host().emitEvent("skipSettingChanged", p);
        } catch (Exception ignore) {
        }
    }

    /** 跳过片头片尾设置 — 总开关 + ±10/±60 stepper, 改动即时生效并回写账号. */
    void showSkipSettingsDialog() {
        LinearLayout ll = new LinearLayout(ctx());
        ll.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * ctx().getResources().getDisplayMetrics().density);
        // 左右内边距与标题对齐(同一 dialogPreferredPadding), 不再散写 3 倍 pad
        int padX = com.jerocine.player.ui.JcDialog.contentPaddingX(ctx());
        ll.setPadding(padX, pad, padX, 0);

        // 弹窗内容文字统一 15sp(2026-10-09 用户拍板: 与列表主文字/按钮同一档)
        final String skipLabel = "启用跳过 (开后片头" + PlayerSkipHelper.DEFAULT_SKIP_INTRO_MS / 1000
                + "s 片尾" + PlayerSkipHelper.DEFAULT_SKIP_OUTRO_MS / 1000 + "s)";
        Switch sw = new Switch(ctx());
        sw.setText(skipLabel);
        sw.setChecked(session.skipEnabled);
        sw.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
        sw.setTextColor(com.jerocine.player.ui.JcUi.col(ctx(), R.color.jc_text));
        ll.addView(sw);

        final TextView introValue = new TextView(ctx());
        final TextView outroValue = new TextView(ctx());
        introValue.setTextColor(com.jerocine.player.ui.JcUi.col(ctx(), R.color.jc_text));
        outroValue.setTextColor(com.jerocine.player.ui.JcUi.col(ctx(), R.color.jc_text));
        // 操作即时生效: stepper 直接改 session 的 skip 值, 无需"保存"
        final LinearLayout introRow = makeStepperRow(pad, -60, -10, 10, 60, delta -> {
            session.skipIntroMs = Math.max(0, session.skipIntroMs + delta * 1000L);
            introValue.setText("片头跳过: " + session.skipIntroMs / 1000 + " 秒");
            emitSkipChanged();
        });
        final LinearLayout outroRow = makeStepperRow(pad, -60, -10, 10, 60, delta -> {
            session.skipOutroMs = Math.max(0, session.skipOutroMs + delta * 1000L);
            outroValue.setText("片尾跳过: " + session.skipOutroMs / 1000 + " 秒");
            emitSkipChanged();
        });

        introValue.setText("片头跳过: " + session.skipIntroMs / 1000 + " 秒");
        introValue.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
        introValue.setPadding(0, pad, 0, 0);
        ll.addView(introValue);
        ll.addView(introRow);

        outroValue.setText("片尾跳过: " + session.skipOutroMs / 1000 + " 秒");
        outroValue.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
        outroValue.setPadding(0, pad, 0, 0);
        ll.addView(outroValue);
        ll.addView(outroRow);

        // 开关 off 时灰度禁用 stepper
        Runnable applyEnabled = () -> {
            boolean on = session.skipEnabled;
            introValue.setAlpha(on ? 1f : 0.4f);
            outroValue.setAlpha(on ? 1f : 0.4f);
            setRowEnabled(introRow, on);
            setRowEnabled(outroRow, on);
        };
        applyEnabled.run();
        sw.setOnCheckedChangeListener((CompoundButton b, boolean isOn) -> {
            session.skipEnabled = isOn;
            applyEnabled.run();
            session.host().renderSkipDot(isOn);
            session.host().showCenterToast(isOn ? "跳过已开启" : "跳过已关闭", 1000);
            emitSkipChanged();
        });

        // 不放"完成"按钮: 开关/stepper 即时生效, 返回键关闭弹窗即可
        com.jerocine.player.ui.JcDialog.custom(ctx())
                .title("跳过片头 / 片尾")
                .content(ll)
                .show();
    }

    // ============================ 弹幕设置面板（2026-12-25 M3） ============================

    /**
     * 弹幕设置面板 —— 透明度/字号/显示区域/速度 档位行(‹ › 循环) + 关闭弹幕。
     * 即改即存(SharedPreferences + Host.onDanmuSettingChanged 应用到 DFM), 无"保存"按钮。
     */
    void showDanmuSettingsDialog() {
        LinearLayout ll = new LinearLayout(ctx());
        ll.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * ctx().getResources().getDisplayMetrics().density);
        int padX = com.jerocine.player.ui.JcDialog.contentPaddingX(ctx());
        ll.setPadding(padX, pad, padX, 0);

        android.content.SharedPreferences prefs = ctx().getSharedPreferences(
                PlayerActivity.PLAYER_PREFS_FILE, android.content.Context.MODE_PRIVATE);
        final int[] opacityIdx = {DanmuSettingsPresets.opacityIndex(prefs.getInt(
                PlayerActivity.PREF_DANMU_OPACITY, DanmuSettingsPresets.OPACITY_DEFAULT))};
        final int[] fontIdx = {DanmuSettingsPresets.fontIndex(prefs.getInt(
                PlayerActivity.PREF_DANMU_FONT, DanmuSettingsPresets.FONT_MILLI_DEFAULT))};
        final int[] areaIdx = {DanmuSettingsPresets.areaIndex(prefs.getInt(
                PlayerActivity.PREF_DANMU_AREA, DanmuSettingsPresets.AREA_BOTTOM_PCT_DEFAULT))};
        final int[] speedIdx = {DanmuSettingsPresets.speedIndex(prefs.getInt(
                PlayerActivity.PREF_DANMU_SPEED, DanmuSettingsPresets.SPEED_MILLI_DEFAULT))};

        TextView opacityLabel = presetLabel("透明度: "
                + DanmuSettingsPresets.OPACITY[opacityIdx[0]] + "%");
        // ⚠️ opacityLabel 只由 makeCycleRow 挂进 row（与其它三行同构）—— 2026-12-25 真机实锤:
        // 此前先 ll.addView(label) 再 row.addView(label), 同一 View 两个 parent →
        // IllegalStateException(child already has a parent), 点弹幕按钮必闪退(am_crash 2026-12-25 11:14)
        ll.addView(makeCycleRow(pad, opacityLabel, dir -> {
            opacityIdx[0] = DanmuSettingsPresets.step(opacityIdx[0], dir,
                    DanmuSettingsPresets.OPACITY.length);
            int v = DanmuSettingsPresets.OPACITY[opacityIdx[0]];
            opacityLabel.setText("透明度: " + v + "%");
            session.host().onDanmuSettingChanged(PlayerActivity.PREF_DANMU_OPACITY, v);
        }));

        TextView fontLabel = presetLabel("字号: "
                + DanmuSettingsPresets.FONT_LABELS[fontIdx[0]]);
        ll.addView(makeCycleRow(pad, fontLabel, dir -> {
            fontIdx[0] = DanmuSettingsPresets.step(fontIdx[0], dir,
                    DanmuSettingsPresets.FONT_MILLI.length);
            int v = DanmuSettingsPresets.FONT_MILLI[fontIdx[0]];
            fontLabel.setText("字号: " + DanmuSettingsPresets.FONT_LABELS[fontIdx[0]]);
            session.host().onDanmuSettingChanged(PlayerActivity.PREF_DANMU_FONT, v);
        }));

        TextView areaLabel = presetLabel("显示区域: "
                + DanmuSettingsPresets.AREA_LABELS[areaIdx[0]]);
        ll.addView(makeCycleRow(pad, areaLabel, dir -> {
            areaIdx[0] = DanmuSettingsPresets.step(areaIdx[0], dir,
                    DanmuSettingsPresets.AREA_BOTTOM_PCT.length);
            int v = DanmuSettingsPresets.AREA_BOTTOM_PCT[areaIdx[0]];
            areaLabel.setText("显示区域: " + DanmuSettingsPresets.AREA_LABELS[areaIdx[0]]);
            session.host().onDanmuSettingChanged(PlayerActivity.PREF_DANMU_AREA, v);
        }));

        TextView speedLabel = presetLabel("速度: "
                + DanmuSettingsPresets.SPEED_LABELS[speedIdx[0]]);
        ll.addView(makeCycleRow(pad, speedLabel, dir -> {
            speedIdx[0] = DanmuSettingsPresets.step(speedIdx[0], dir,
                    DanmuSettingsPresets.SPEED_MILLI.length);
            int v = DanmuSettingsPresets.SPEED_MILLI[speedIdx[0]];
            speedLabel.setText("速度: " + DanmuSettingsPresets.SPEED_LABELS[speedIdx[0]]);
            session.host().onDanmuSettingChanged(PlayerActivity.PREF_DANMU_SPEED, v);
        }));

        Button closeDanmu = new Button(ctx());
        closeDanmu.setText("关闭弹幕");
        closeDanmu.setAllCaps(false);
        closeDanmu.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
        closeDanmu.setBackgroundResource(R.drawable.jc_step_btn_bg);
        closeDanmu.setTextColor(ctx().getResources().getColorStateList(R.color.jc_step_btn_text));
        // 关闭弹幕同时收起面板（toggleDanmu 已 toast 状态）；panelRef 在 show() 后回填
        final android.app.AlertDialog[] panelRef = new android.app.AlertDialog[1];
        closeDanmu.setOnClickListener(b -> {
            session.host().toggleDanmu(); // on→off + toast
            if (panelRef[0] != null && panelRef[0].isShowing()) panelRef[0].dismiss();
        });
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        closeLp.topMargin = pad;
        ll.addView(closeDanmu, closeLp);

        panelRef[0] = com.jerocine.player.ui.JcDialog.custom(ctx())
                .title("弹幕设置")
                .content(ll)
                .show();
    }

    /** 设置档位行的中部文字(名称+当前值)。 */
    private TextView presetLabel(String text) {
        TextView tv = new TextView(ctx());
        tv.setText(text);
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setTextColor(com.jerocine.player.ui.JcUi.col(ctx(), R.color.jc_text));
        tv.setGravity(android.view.Gravity.CENTER);
        return tv;
    }

    /** 弹幕设置档位行: [‹] label [›], 左右循环, 样式对齐 makeStepperRow(2026-12-25 M3)。 */
    private LinearLayout makeCycleRow(int pad, TextView label, IntConsumer onStep) {
        LinearLayout row = new LinearLayout(ctx());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, pad / 2, 0, 0);
        int gap = (int) (4 * ctx().getResources().getDisplayMetrics().density);
        int[] steps = {-1, 1};
        for (int i = 0; i < steps.length; i++) {
            final int s = steps[i];
            Button b = new Button(ctx());
            b.setText(s < 0 ? "‹" : "›");
            b.setAllCaps(false);
            b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
            b.setFocusable(true);
            b.setBackgroundResource(R.drawable.jc_step_btn_bg);
            b.setTextColor(ctx().getResources().getColorStateList(R.color.jc_step_btn_text));
            b.setOnFocusChangeListener((v, hasFocus) ->
                    v.animate().scaleX(hasFocus ? 1.12f : 1f).scaleY(hasFocus ? 1.12f : 1f)
                            .setDuration(120).start());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(gap, 0, gap, 0);
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> onStep.accept(s));
            row.addView(b);
            if (i == 0) { // label 夹在 ‹ 与 › 中间
                LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 2f);
                label.setLayoutParams(midLp);
                row.addView(label);
            }
        }
        return row;
    }

    private void setRowEnabled(LinearLayout row, boolean on) {
        for (int i = 0; i < row.getChildCount(); i++) {
            row.getChildAt(i).setEnabled(on);
        }
    }

    interface IntConsumer {
        void accept(int v);
    }

    /** 一行 4 个 step 按钮: [-60s][-10s][+10s][+60s], D-pad 可聚焦. */
    private LinearLayout makeStepperRow(int pad, int s1, int s2, int s3, int s4, IntConsumer onStep) {
        LinearLayout row = new LinearLayout(ctx());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, pad / 2, 0, 0);
        int[] steps = {s1, s2, s3, s4};
        for (int step : steps) {
            final int s = step;
            Button b = new Button(ctx());
            b.setText((s > 0 ? "+" : "") + s + "s");
            b.setAllCaps(false);
            b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
            b.setFocusable(true);
            b.setBackgroundResource(R.drawable.jc_step_btn_bg);
            b.setTextColor(ctx().getResources().getColorStateList(R.color.jc_step_btn_text));
            b.setOnFocusChangeListener((v, hasFocus) ->
                    v.animate().scaleX(hasFocus ? 1.12f : 1f).scaleY(hasFocus ? 1.12f : 1f)
                            .setDuration(120).start());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            int gap = (int) (4 * ctx().getResources().getDisplayMetrics().density);
            lp.setMargins(gap, 0, gap, 0);
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> onStep.accept(s));
            row.addView(b);
        }
        return row;
    }

}
