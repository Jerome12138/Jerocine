package com.jerocine.player;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.jerocine.player.data.LiveFavourites;
import com.jerocine.player.ui.LiveColumnAdapter;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 直播浮层控制器（三列定稿，2026-12-04）。
 *
 * <p>浮层只有三列：**源 / 频道 / 指南**（分组列已删除，频道列直接显示全部频道）。
 * 列宽按当前焦点列决定（总宽恒定 680dp = 720 浮层 − 24 padding − 16 列间距）：
 * <pre>
 *   焦点在源       [源 180dp]      [频道 240dp] [指南 260dp]
 *   焦点在频道/指南 [源 40dp 窄条] [频道 285dp] [指南 355dp]
 * </pre>
 * 源列展开时**频道与指南一起收窄**；指南只是变窄，不再收成窄条（2026-12-04 用户定稿）。
 *
 * <p>播放器侧的切台/换源动作经 {@link Host} 回调交回宿主，避免循环依赖。
 */
public final class LiveOverlayController {

    /** 宿主回调：浮层内需要触发的播放动作。 */
    public interface Host {
        /** 源列选中某源 → 切源。 */
        void switchSource(int pos);
        /** 频道列选中某频道 → 切台播放。 */
        void switchChannel(int pos);
    }

    private static final String TAG = "LiveOverlay";
    private static final String FAV_PREFS = "live_favourites";
    /** 焦点重试间隔：跨一帧，等 RecyclerView 把新可见列的子 View 布局出来。 */
    private static final long FOCUS_RETRY_DELAY_MS = 16L;

    // ---- 列宽（dp）。总宽恒定 680 = 720 浮层 - 24(padding) - 16(两个 8dp 列间距) ----
    // 常态 [源 40] [频道 285] [指南 355]
    // 唤出 [源 180] [频道 240] [指南 260]
    // 2026-12-04 用户定稿：频道列比上一版窄 25%；源展开也窄 25%；源展开时**频道与指南一起收窄**，
    // 指南只是变窄而不是收成窄条（窄条只保留在源列一侧）。
    private static final int W_SRC_NARROW_DP = 40;
    private static final int W_SRC_WIDE_DP = 180;
    private static final int W_CHANNELS_DP = 285;
    private static final int W_CHANNELS_WIDE_SRC_DP = 240;
    private static final int W_GUIDE_DP = 355;
    private static final int W_GUIDE_WIDE_SRC_DP = 260;
    /** 列宽过渡时长：与 UI 稿 `.layer{transition:width .3s}` 一致。 */
    private static final long COL_WIDTH_ANIM_MS = 300L;

    /** 浮层内临时提示的停留时长（与中央 toast 的短提示同量级）。 */
    private static final long HINT_FLASH_MS = 2000L;

    private final Context context;
    private final View overlay;
    private final RecyclerView colSrc;
    private final RecyclerView colChannels;
    private final RecyclerView colGuide;

    /** 列容器（宽度的落点）：源列是 FrameLayout（窄条与卡片叠放），频道/指南是普通纵向容器。 */
    private final View srcWrap;
    private final View channelsWrap;
    private final View guideWrap;
    /** 源列双形态内容（卡片 ⇄ 窄条）。指南列只有一种形态，只是宽度变化（2026-12-04）。 */
    private final View srcCard;
    private final View srcNarrow;

    private final LiveUiState uiState = new LiveUiState();
    private final LiveFavourites favourites;
    private final LiveColumnAdapter srcAdapter;
    private final LiveColumnAdapter channelAdapter;
    private final LiveColumnAdapter guideAdapter;

    private Host host;

    // 当前源数据（由宿主 push）
    private List<String> sourceNames = new ArrayList<>();
    private String currentSourceId = "";
    private List<String> currentTitles = new ArrayList<>();
    private int currentSourceIndex;
    private int currentChannelIndex;

    /** 「只看收藏」视图（长按 MENU / 触屏长按频道列头切换）。 */
    private boolean favouritesOnly;
    /** 频道列当前视图：显示下标 → 源内原始下标（全部 = 恒等，收藏 = 子集）。 */
    private List<Integer> visibleChannels = new ArrayList<>();

    /** 接口根（到 /api/v1）；空 = 不拉 EPG（指南列不渲染）。 */
    private String apiBase = "";
    /** 左下角提示位（UI 稿 .hint）：默认是操作说明；临时提示会借用它 2s。 */
    private final TextView hintView;
    private final Handler hintHandler = new Handler(Looper.getMainLooper());

    /** 列头副标（UI 稿 .lhead .sub）：源数 / 频道数 / 当前频道名。 */
    private final TextView srcSub;
    private final TextView channelsSub;
    private final TextView guideSub;
    /** 源列窄条宽度是否处于展开态（宿主按键路由不需要它，内部动画用）。 */
    private boolean srcExpanded;

    /** EPG 拉取器（宿主注入；null 时指南列不渲染）。 */
    private LiveEpgClient epgClient;
    /** 当前频道的 EPG 匹配线索。 */
    private String currentTvgId = "";
    private String currentTvgName = "";

    public LiveOverlayController(Context context, View overlay,
                                 RecyclerView colSrc, RecyclerView colChannels,
                                 RecyclerView colGuide) {
        this.context = context;
        this.overlay = overlay;
        this.colSrc = colSrc;
        this.colChannels = colChannels;
        this.colGuide = colGuide;
        this.srcWrap = overlay.findViewById(R.id.column_src_wrap);
        this.channelsWrap = overlay.findViewById(R.id.column_channels_wrap);
        this.guideWrap = overlay.findViewById(R.id.column_guide_wrap);
        this.srcCard = overlay.findViewById(R.id.src_card);
        this.srcNarrow = overlay.findViewById(R.id.src_narrow);
        this.srcSub = overlay.findViewById(R.id.column_src_sub);
        this.channelsSub = overlay.findViewById(R.id.column_channels_sub);
        this.guideSub = overlay.findViewById(R.id.column_guide_sub);
        this.hintView = overlay.findViewById(R.id.overlay_hint);

        SharedPreferences prefs = context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE);
        this.favourites = loadFavourites(prefs);

        // 三个 RecyclerView 必须各用**独立**的 LayoutManager 实例：
        // 同一个 LM 挂到多个 RecyclerView 会抛 IllegalStateException(LM 已 attached)。
        colSrc.setLayoutManager(new LinearLayoutManager(context, RecyclerView.VERTICAL, false));
        colChannels.setLayoutManager(new LinearLayoutManager(context, RecyclerView.VERTICAL, false));
        colGuide.setLayoutManager(new LinearLayoutManager(context, RecyclerView.VERTICAL, false));

        this.srcAdapter = new LiveColumnAdapter(context, pos -> {
            if (host != null) host.switchSource(pos);
        });
        // 点击/触屏走这里 —— 「只看收藏」是子集，显示第 N 行不等于第 N 个频道，必须换算。
        this.channelAdapter = new LiveColumnAdapter(context, pos -> {
            int orig = originalIndexOf(pos);
            if (orig >= 0 && host != null) host.switchChannel(orig);
        });
        this.guideAdapter = new LiveColumnAdapter(context, pos -> { /* 指南列只读 */ });
        // 频道列长按 = 切收藏（平板/触屏盒子没有 MENU 键）
        channelAdapter.setOnRowLongClick(this::toggleCollectAt);
        colSrc.setAdapter(srcAdapter);
        colChannels.setAdapter(channelAdapter);
        colGuide.setAdapter(guideAdapter);

        // 触屏：长按频道列头 = 切「只看收藏」（Pad 没有 MENU 键，2026-12-04 用户指定）
        View head = overlay.findViewById(R.id.channels_head);
        if (head != null) {
            head.setOnLongClickListener(v -> {
                toggleFavouritesOnly();
                return true;
            });
        }
    }

    public void attach(Host h) { this.host = h; }

    /** 注入接口根与 EPG 拉取器（宿主在 onCreate 调用）。 */
    public void setEpgSource(String apiBase, LiveEpgClient client) {
        this.apiBase = apiBase == null ? "" : apiBase.trim();
        this.epgClient = client;
    }

    /** 浮层状态（宿主按键路由读 state + currentColumn）。 */
    public LiveUiState uiState() { return uiState; }

    /** 浮层是否打开。 */
    public boolean isOpen() {
        return overlay != null && overlay.getVisibility() == View.VISIBLE;
    }

    /**
     * 浮层内临时提示（如「该源暂无可用频道」「暂无收藏 · 长按频道可收藏」）。
     *
     * <p>浮层开着时中央 toast 会被 720dp 的浮层本体盖住，所以这类反馈借用左下角
     * 提示位显示，{@link #HINT_FLASH_MS} 后自动恢复默认操作说明。
     */
    public void flashHint(String msg) {
        if (hintView == null || msg == null || msg.isEmpty()) return;
        hintView.setText(msg);
        hintView.setTextColor(ContextCompat.getColor(context, R.color.jc_accent));
        hintHandler.removeCallbacksAndMessages(null);
        hintHandler.postDelayed(this::resetHint, HINT_FLASH_MS);
    }

    /** 提示位恢复默认文案（按源列是否展开选一条）。 */
    private void resetHint() {
        if (hintView == null) return;
        hintHandler.removeCallbacksAndMessages(null);
        hintView.setText(srcExpanded
                ? R.string.live_overlay_hint_src : R.string.live_overlay_hint);
        hintView.setTextColor(ContextCompat.getColor(context, R.color.jc_text_tertiary));
    }

    // ============================ 开/关/切列 ============================

    /**
     * 打开浮层：**恒为常态**（焦点在频道列、源列窄条），不记忆上次所在列
     * （2026-12-04 用户要求）。刷新三列数据 + 拉一次指南。
     */
    public void open() {
        uiState.openOverlay(); // 内部已把 currentColumn 置为 CHANNELS
        favouritesOnly = false;
        srcExpanded = false;
        resetHint();
        overlay.setVisibility(View.VISIBLE);
        refreshAll();
        applyColumnLayout(false); // 打开时不播动画，直接就位
        // 指南列在 refreshAll 里被清空，开关浮层不会触发 onChannelChanged，
        // 所以这里必须自己拉一次 —— 否则不切台直接开浮层，指南列永远是空的。
        refreshGuide();
        focusChannelRow(currentRowOfCurrentChannel());
    }

    /** 关闭浮层：清焦点 + GONE。 */
    public void close() {
        if (!isOpen()) return;
        View focused = overlay.findFocus();
        if (focused != null) focused.clearFocus();
        uiState.closeOverlay();
        overlay.setVisibility(View.GONE);
    }

    /** ←→ 横移当前列（不回绕，到头停住）。焦点列变化即驱动窄条形态切换。 */
    public void moveColumn(boolean right) {
        LiveKeyRouter.Column cur = toRouterColumn(uiState.currentColumn());
        LiveKeyRouter.Column next = LiveKeyRouter.moveColumn(cur, right);
        if (next == cur) return;
        uiState.setCurrentColumn(toLiveColumn(next));
        applyColumnLayout(true);
        focusCurrentColumn();
    }

    /** OK 执行当前列动作：作用在**当前焦点行**（无焦点时回退选中项）。 */
    public void activate() {
        switch (uiState.currentColumn()) {
            case SRC: if (host != null) host.switchSource(rowOf(srcAdapter)); break;
            case CHANNELS: {
                int orig = originalIndexOf(rowOf(channelAdapter));
                if (orig >= 0 && host != null) host.switchChannel(orig);
                break;
            }
            case GUIDE: break; // 指南列只读
        }
    }

    /** 频道列聚焦行切换收藏（MENU 短按）：先取焦点行，刷新后把焦点还给同一行。 */
    public void toggleCollect() {
        if (uiState.currentColumn() != LiveUiState.Column.CHANNELS) return;
        toggleCollectAt(rowOf(channelAdapter));
    }

    /**
     * 切换「只看收藏」（长按 MENU / 触屏长按频道列头）。
     *
     * <p>无收藏时**只提示、不切换**（2026-12-04 用户定稿）：切到一个空列表只会让人以为坏了。
     */
    public void toggleFavouritesOnly() {
        if (!favouritesOnly) {
            if (countFavourites() == 0) {
                flashHint(context.getString(R.string.live_fav_only_empty));
                return;
            }
            favouritesOnly = true;
        } else {
            favouritesOnly = false;
        }
        refreshChannel();
        // 只在焦点本来就在频道列时才重新定位；从源列长按触发时不要把焦点抢过来
        if (uiState.currentColumn() == LiveUiState.Column.CHANNELS) {
            focusChannelRow(currentRowOfCurrentChannel());
        }
    }

    /** 当前是否处于「只看收藏」视图（宿主用于提示/测试）。 */
    public boolean isFavouritesOnly() { return favouritesOnly; }

    private int countFavourites() {
        int n = 0;
        for (int i = 0; i < currentTitles.size(); i++) {
            if (favourites.isCollected(currentSourceId, i)) n++;
        }
        return n;
    }

    /**
     * 按**显示下标**切换收藏（触屏长按直接给行号，不依赖焦点）。
     */
    private void toggleCollectAt(int displayPos) {
        int orig = originalIndexOf(displayPos);
        if (currentSourceId.isEmpty() || orig < 0) return;
        favourites.toggleCollect(currentSourceId, orig);
        persistFavourites();
        refreshChannel();
        // 刷新会丢焦点：按**原始下标**在新视图里找回位置再补焦点
        int newPos = visibleChannels.indexOf(orig);
        focusChannelRow(newPos >= 0 ? newPos : 0);
    }

    /** 当前作用于该列的行：优先焦点行，未聚焦时回退选中项。 */
    private static int rowOf(LiveColumnAdapter a) {
        int f = a.focusedIndex();
        return f >= 0 ? f : a.currentIndex();
    }

    // ============================ 数据同步 ============================

    /** 源列表变化时刷新源列（一般仅首次）。 */
    public void setSources(List<String> names) {
        this.sourceNames = names != null ? new ArrayList<>(names) : new ArrayList<>();
        srcAdapter.setRows(this.sourceNames, null);
        srcAdapter.setCurrentIndex(currentSourceIndex);
        if (srcSub != null) srcSub.setText(String.valueOf(this.sourceNames.size()));
    }

    /**
     * 切台/换源/切源后由宿主调用：同步当前源数据、刷新频道列与选中态。
     *
     * <p>{@code groups} 参数保留只为兼容宿主调用点，**不再参与任何渲染**
     * （分组列已删除，频道行也不显示分组名）。
     */
    public void onChannelChanged(String sourceId, List<String> titles, List<String> groups,
                                 int sourceIndex, int channelIndex) {
        onChannelChanged(sourceId, titles, groups, null, null, sourceIndex, channelIndex);
    }

    /** 带 EPG 线索的版本（tvgIds/tvgNames 与 titles 等长，可空）。 */
    public void onChannelChanged(String sourceId, List<String> titles, List<String> groups,
                                 List<String> tvgIds, List<String> tvgNames,
                                 int sourceIndex, int channelIndex) {
        boolean sourceChanged = !this.currentSourceId.equals(sourceId == null ? "" : sourceId);
        this.currentSourceId = sourceId == null ? "" : sourceId;
        this.currentTitles = titles != null ? new ArrayList<>(titles) : new ArrayList<>();
        this.currentSourceIndex = sourceIndex;
        this.currentChannelIndex = channelIndex;
        this.currentTvgId = pick(tvgIds, channelIndex);
        this.currentTvgName = pick(tvgNames, channelIndex);
        srcAdapter.setCurrentIndex(sourceIndex);
        // 换源后收藏视图里的行号全部失效：退出收藏视图回到全部，避免空/错位列表。
        if (sourceChanged && favouritesOnly) favouritesOnly = false;
        refreshChannel();
        refreshGuide();
    }

    /** 观看结算（宿主在切台/退出时调用）：达门槛才计入，随即落盘。 */
    public void recordWatch(String sourceId, int channelIndex, long watchMs) {
        if (sourceId == null || sourceId.isEmpty()) return;
        favourites.recordWatch(sourceId, channelIndex, watchMs);
        persistFavourites();
    }

    // ============================ 内部：刷新/焦点 ============================

    private void refreshAll() {
        srcAdapter.setRows(sourceNames, null);
        srcAdapter.setCurrentIndex(currentSourceIndex);
        refreshChannel();
        guideAdapter.setRows(new ArrayList<>(), null);
        guideAdapter.setCurrentIndex(0);
    }

    /** 刷新频道列：全部频道 或 只看收藏（无分组投影）。 */
    private void refreshChannel() {
        List<String> titles = new ArrayList<>();
        List<Boolean> stars = new ArrayList<>();

        // 整表 notifyDataSetChanged 会重建所有行、把焦点弄丢。若刷新前这一列本来持有焦点
        // （触屏点行切台 / 遥控在频道列按 OK），刷新后要还给新的当前行。
        boolean hadFocus = colChannels.findFocus() != null;

        Set<Integer> favs = collectSet();
        visibleChannels = favouritesOnly
                ? LiveGrouping.favouriteIndexes(currentTitles.size(), favs)
                : LiveGrouping.allIndexes(currentTitles.size());

        for (int orig : visibleChannels) {
            if (orig < 0 || orig >= currentTitles.size()) continue;
            titles.add(currentTitles.get(orig));
            stars.add(!favouritesOnly && favs.contains(orig));
        }

        // 收藏视图为空：给一行说明（不可点），否则是一整列空白，看起来像坏了。
        // 全部视图为空说明该源真没有频道，不该冒出一句「暂无收藏」——留空即可。
        if (titles.isEmpty()) {
            if (favouritesOnly) {
                titles.add(context.getString(R.string.live_fav_only_empty));
                stars.add(false);
            }
            channelAdapter.setRows(titles, stars);
            channelAdapter.setCurrentIndex(-1);
            if (channelsSub != null) channelsSub.setText(channelSubText(0));
            return;
        }

        channelAdapter.setRows(titles, stars);
        int row = currentRowOfCurrentChannel();
        channelAdapter.setCurrentIndex(row);
        if (hadFocus && isOpen()) focusRowWhenReady(colChannels, row);
        if (channelsSub != null) channelsSub.setText(channelSubText(visibleChannels.size()));
    }

    /** 列头副标：「全部 94」/「收藏 3」。 */
    private String channelSubText(int n) {
        return favouritesOnly ? ("收藏 " + n) : ("全部 " + n);
    }

    /** 当前频道在当前视图里的行号；不在视图内则 0（不谎报「正在播」）。 */
    private int currentRowOfCurrentChannel() {
        int proj = visibleChannels.indexOf(currentChannelIndex);
        return proj >= 0 ? proj : 0;
    }

    private Set<Integer> collectSet() {
        Set<Integer> favs = new LinkedHashSet<>();
        if (currentSourceId.isEmpty()) return favs;
        for (int i = 0; i < currentTitles.size(); i++) {
            if (favourites.isCollected(currentSourceId, i)) favs.add(i);
        }
        return favs;
    }

    /** 取某下标对应的字符串（列表空/越界返回空串）。 */
    private static String pick(List<String> list, int idx) {
        if (list == null || idx < 0 || idx >= list.size()) return "";
        String v = list.get(idx);
        return v == null ? "" : v;
    }

    /**
     * 拉取并渲染指南列（当前频道的 EPG）。
     *
     * <p>**无数据不渲染**：没配 apiBase / 没注入拉取器 / 拉回来是空 → 指南列置空，
     * 不出现一列空节目。回调在快速切台时可能后到，用「线索是否仍是当前频道」做守卫。
     */
    private void refreshGuide() {
        if (guideSub != null) guideSub.setText(pick(currentTitles, currentChannelIndex));
        setGuidePlaceholder("节目单加载中…");
        if (epgClient == null || apiBase.isEmpty() || currentSourceId.isEmpty()) {
            // 这是**端侧**没拿到接口根（不是源没配节目单）：说明清楚，别让用户以为是源的问题
            setGuidePlaceholder("节目单接口未就绪");
            return;
        }
        final String srcKey = currentSourceId;
        final int reqIndex = currentChannelIndex;   // ← 用**下标**做守卫，不用频道名
        final String chName = pick(currentTitles, currentChannelIndex);
        final String tvgId = currentTvgId;
        final String tvgName = currentTvgName;
        epgClient.fetch(apiBase, srcKey, tvgId, tvgName, chName, result -> {
            // 守卫：结果回来时若频道已经切走，丢弃这次结果（避免旧节目单覆盖新频道）。
            if (!srcKey.equals(currentSourceId) || reqIndex != currentChannelIndex) {
                return;
            }
            applyGuide(result);
        });
    }

    private void applyGuide(LiveEpgClient.Result result) {
        // 优先采信服务端算出的 now（端侧时钟可能不准），拿不到再回退本地时钟
        List<LiveGuide.Row> rows = LiveGuide.buildRows(
                result.programmes, System.currentTimeMillis(), null, result.now);
        if (rows.isEmpty()) {
            clearGuide();
            return;
        }
        List<String> names = new ArrayList<>();
        for (LiveGuide.Row r : rows) {
            // 时间在行间隙（行首前缀），行本体只显示节目名
            names.add(r.timeLabel + "   " + r.title);
        }
        guideAdapter.setRows(names, null);
        int cur = LiveGuide.currentIndex(rows);
        guideAdapter.setCurrentIndex(cur >= 0 ? cur : 0);
        // 滚到当前节目（异常路径兜底）：服务端已按「正在播 + 接下来 N 条」裁剪，正常 cur == 0。
        if (cur > 0 && colGuide != null) {
            final int target = cur;
            colGuide.post(() -> colGuide.scrollToPosition(target));
        }
    }

    private void clearGuide() {
        // 无数据也要告诉用户「是没节目单」而不是一片空白。
        setGuidePlaceholder("暂无节目单");
    }

    /** 指南列占位行（不可点：rows 与 currentIndex 分离）。 */
    private void setGuidePlaceholder(String text) {
        if (guideAdapter == null) return;
        List<String> rows = new ArrayList<>();
        rows.add(text);
        guideAdapter.setRows(rows, null);
        guideAdapter.setCurrentIndex(-1);
    }

    /** 显示下标 → 源内原始下标（越界返回 -1）。 */
    private int originalIndexOf(int displayPos) {
        return LiveGrouping.sourceIndexOf(visibleChannels, displayPos);
    }

    // ============================ 布局：三列宽度与窄条形态 ============================

    /**
     * 按当前焦点列布置三列：源列 卡片 ⇄ 窄条；频道与指南跟随调宽（指南恒卡片）。
     *
     * @param animate true = 播 300ms 宽度过渡（切列时）；false = 直接到位（开浮层时）
     */
    private void applyColumnLayout(boolean animate) {
        LiveKeyRouter.Column cur = toRouterColumn(uiState.currentColumn());
        boolean wide = cur == LiveKeyRouter.Column.SRC;
        srcExpanded = wide;

        // 形态切换：只有源列是「卡片 ⇄ 窄条」；指南恒卡片，只改宽度（2026-12-04）
        setShown(srcCard, wide);
        setShown(srcNarrow, !wide);

        int srcTarget = dp(wide ? W_SRC_WIDE_DP : W_SRC_NARROW_DP);
        int chTarget = dp(wide ? W_CHANNELS_WIDE_SRC_DP : W_CHANNELS_DP);
        int guideTarget = dp(wide ? W_GUIDE_WIDE_SRC_DP : W_GUIDE_DP);
        if (animate) {
            animateWidths(srcTarget, chTarget, guideTarget);
        } else {
            setWidth(srcWrap, srcTarget);
            setWidth(channelsWrap, chTarget);
            setWidth(guideWrap, guideTarget);
        }

        // 卡片底：源列只有展开态才有底（窄条刻意不带圆角背景）；频道/指南恒有，当前列加深
        if (wide) {
            setColumnCurrent(srcWrap, cur == LiveKeyRouter.Column.SRC);
        } else {
            srcWrap.setBackground(null);
        }
        setColumnCurrent(channelsWrap, cur == LiveKeyRouter.Column.CHANNELS);
        setColumnCurrent(guideWrap, cur == LiveKeyRouter.Column.GUIDE);

        // 提示文案跟着形态走（「← 切源」⇄「→ 收起源」）。切列时顺手清掉临时提示：
        // 用户已经换了操作方向，旧的「暂无收藏」之类留着只会误导。
        resetHint();
    }

    /**
     * 一个动画同时驱动三列宽度：三列的 from/to 都算好后用同一个插值推进，
     * 中途总宽恒定（各列各自跑会有一帧总数超出 680、把某列挤出浮层）。
     */
    private void animateWidths(int srcTarget, int chTarget, int guideTarget) {
        final int srcFrom = widthOf(srcWrap);
        final int chFrom = widthOf(channelsWrap);
        final int guideFrom = widthOf(guideWrap);
        if (srcFrom == srcTarget && chFrom == chTarget && guideFrom == guideTarget) return;
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(COL_WIDTH_ANIM_MS);
        anim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            setWidth(srcWrap, Math.round(srcFrom + (srcTarget - srcFrom) * t));
            setWidth(channelsWrap, Math.round(chFrom + (chTarget - chFrom) * t));
            setWidth(guideWrap, Math.round(guideFrom + (guideTarget - guideFrom) * t));
        });
        anim.start();
    }

    private static void setShown(View v, boolean shown) {
        if (v == null) return;
        int want = shown ? View.VISIBLE : View.GONE;
        if (v.getVisibility() != want) v.setVisibility(want);
    }

    private static int widthOf(View v) {
        if (v == null || v.getLayoutParams() == null) return 0;
        return v.getLayoutParams().width;
    }

    private static void setWidth(View v, int px) {
        if (v == null || v.getLayoutParams() == null) return;
        if (v.getLayoutParams().width == px) return;
        v.getLayoutParams().width = px;
        v.setLayoutParams(v.getLayoutParams());
    }

    private int dp(int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }

    private void setColumnCurrent(View wrap, boolean current) {
        if (wrap == null) return;
        wrap.setBackgroundResource(current
                ? R.drawable.jc_live_column_bg_current : R.drawable.jc_live_column_bg);
    }

    private void focusChannelRow(int idx) {
        if (colChannels == null) return;
        colChannels.scrollToPosition(idx);
        focusRowWhenReady(colChannels, idx);
    }

    /** 聚焦当前列：频道列落当前频道行、源列落当前源行、指南列落正在播。 */
    private void focusCurrentColumn() {
        RecyclerView v = currentColumnView();
        if (v == null) return;
        int target;
        switch (uiState.currentColumn()) {
            case CHANNELS: target = currentRowOfCurrentChannel(); break;
            case SRC: target = currentSourceIndex; break;
            default: target = Math.max(0, guideAdapter.currentIndex());
        }
        if (target < 0) target = 0;
        v.scrollToPosition(target);
        focusRowWhenReady(v, target);
    }

    /**
     * 等目标行真正存在再 requestFocus。
     *
     * <p>列从 GONE 转 VISIBLE 的第一帧还没有子 View：此时 {@code findViewHolderForAdapterPosition}
     * 返回 null，单次 post 会静默丢焦点 —— 没有 View 持焦后 ↑↓ 全部无人消费，浮层卡死在
     * 「看得见但选不动」（2026-12-03 真机实测）。
     *
     * <p>逐帧重试最多 3 次（每帧 16ms，约 48ms，用户无感）；仍拿不到就 {@code requestFocus}
     * 兜底让 RecyclerView 自己选一个可聚焦子 View，至少 ↑↓ 还能走。
     */
    private void focusRowWhenReady(RecyclerView v, int pos) {
        focusRowAttempt(v, pos, 0);
    }

    private void focusRowAttempt(RecyclerView v, int pos, int attempt) {
        v.postDelayed(() -> {
            RecyclerView.ViewHolder vh = v.findViewHolderForAdapterPosition(pos);
            if (vh != null) {
                vh.itemView.requestFocus();
                return;
            }
            if (attempt < 3) {
                focusRowAttempt(v, pos, attempt + 1);
            } else {
                v.requestFocus();
            }
        }, attempt == 0 ? 0L : FOCUS_RETRY_DELAY_MS);
    }

    private RecyclerView currentColumnView() {
        switch (uiState.currentColumn()) {
            case SRC: return colSrc;
            case GUIDE: return colGuide;
            default: return colChannels;
        }
    }

    private static LiveKeyRouter.Column toRouterColumn(LiveUiState.Column c) {
        switch (c) {
            case SRC: return LiveKeyRouter.Column.SRC;
            case GUIDE: return LiveKeyRouter.Column.GUIDE;
            default: return LiveKeyRouter.Column.CHANNELS;
        }
    }

    private static LiveUiState.Column toLiveColumn(LiveKeyRouter.Column c) {
        switch (c) {
            case SRC: return LiveUiState.Column.SRC;
            case GUIDE: return LiveUiState.Column.GUIDE;
            default: return LiveUiState.Column.CHANNELS;
        }
    }

    // ============================ 收藏持久化 ============================

    private static final String K_COLLECT = "collect";
    private static final String K_RECENT = "recent";

    private SharedPreferences prefs() {
        return context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE);
    }

    private void persistFavourites() {
        prefs().edit()
                .putStringSet(K_COLLECT, new java.util.HashSet<>(favourites.collectList()))
                .putString(K_RECENT, serializeRecent())
                .apply();
    }

    /** 序列化：`src#ch#ts` 用 `;` 分隔（最近观看顺序即列表顺序）。 */
    private String serializeRecent() {
        StringBuilder sb = new StringBuilder();
        for (LiveFavourites.Recent r : favourites.recentList()) {
            if (sb.length() > 0) sb.append(';');
            sb.append(r.sourceId).append('#').append(r.channelIndex).append('#').append(r.ts);
        }
        return sb.toString();
    }

    private static LiveFavourites loadFavourites(SharedPreferences p) {
        LiveFavourites f = new LiveFavourites();
        for (String k : p.getStringSet(K_COLLECT, new java.util.HashSet<>())) {
            int sep = k.indexOf('#');
            if (sep > 0) {
                try {
                    String sid = k.substring(0, sep);
                    int ch = Integer.parseInt(k.substring(sep + 1));
                    if (!f.isCollected(sid, ch)) f.toggleCollect(sid, ch);
                } catch (NumberFormatException ignore) {
                }
            }
        }
        String rec = p.getString(K_RECENT, "");
        if (rec != null && !rec.isEmpty()) {
            for (String item : rec.split(";")) {
                String[] parts = item.split("#");
                if (parts.length != 3) continue;
                try {
                    f.restoreRecent(parts[0], Integer.parseInt(parts[1]), Long.parseLong(parts[2]));
                } catch (NumberFormatException ignore) {
                }
            }
        }
        return f;
    }
}
