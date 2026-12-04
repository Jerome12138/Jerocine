package com.jerocine.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.animation.ValueAnimator;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.LinearLayout;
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
 * 四列浮层控制器（M1 拆分，2026-12-03）。
 *
 * <p>自持浮层的全部状态与操作：四列适配器、滑动窗口可见性、当前列、选中态、焦点、
 * ⭐收藏/最近观看、顶部频道信息条。播放器侧的切台/换源动作经 {@link Host} 回调交回宿主，
 * 避免控制器与播放器循环依赖。
 *
 * <p>宿主（LivePlayerActivity）职责：创建本控制器、在按键路由里转发浮层动作、
 * 切台/换源后调用 {@link #onChannelChanged} 同步数据与高亮。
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

    /** 选中列 / 未选中列的权重（三列可见时当前列约占 48%）。 */
    private static final float COL_WEIGHT_CURRENT = 1.5f;
    private static final float COL_WEIGHT_OTHER = 0.8f;
    /** 列宽过渡时长：与行聚焦缩放同节奏，避免布局跳跃。 */
    private static final long COL_WIDTH_ANIM_MS = 180L;
    /** 浮层内临时提示的停留时长（与中央 toast 的短提示同量级）。 */
    private static final long HINT_FLASH_MS = 2000L;

    private final Context context;
    private final View overlay;
    private final RecyclerView colSrc;
    private final RecyclerView colGroup;
    private final RecyclerView colChannels;
    private final RecyclerView colGuide;

    private final LiveUiState uiState = new LiveUiState();
    private final LiveFavourites favourites;
    private final LiveColumnAdapter srcAdapter;
    private final LiveColumnAdapter groupAdapter;
    private final LiveColumnAdapter channelAdapter;
    private final LiveColumnAdapter guideAdapter;

    private Host host;

    // 当前源数据（由宿主 push，用于刷新各列与选中态）
    private List<String> sourceNames = new ArrayList<>();
    private String currentSourceId = "";
    private List<String> currentTitles = new ArrayList<>();
    /** 与 currentTitles 等长的分组名（源内频道顺序），空串表示未分组。 */
    private List<String> currentGroups = new ArrayList<>();
    private int currentSourceIndex;
    private int currentChannelIndex;

    /** 分类列（⭐收藏 / 最近观看 / 真实分组），由 {@link LiveGrouping} 归集。 */
    private List<LiveGrouping.Category> categories = new ArrayList<>();
    /** 频道列当前投影：显示下标 → 源内原始下标。空表示显示全部。 */
    private List<Integer> visibleChannels = new ArrayList<>();
    /** 当前选中的分类下标（分组列）。 */
    private int currentCategoryPos;

    /** 接口根（到 /api/v1）；空 = 不拉 EPG（指南列不渲染）。 */
    private String apiBase = "";
    /** 左下角提示位（UI 稿 .hint）：默认是操作说明；临时提示会借用它 2s。 */
    private final TextView hintView;
    private final Handler hintHandler = new Handler(Looper.getMainLooper());

    /** 四列列头副标（UI 稿 .lhead .sub）：源数 / 分类数 / 当前分组名 / 当前频道名。 */
    private final TextView srcSub;
    private final TextView groupSub;
    private final TextView channelsSub;
    private final TextView guideSub;
    /** EPG 拉取器（宿主注入；null 时指南列不渲染）。 */
    private LiveEpgClient epgClient;
    /** 当前频道的 EPG 匹配线索。 */
    private String currentTvgId = "";
    private String currentTvgName = "";

    public LiveOverlayController(Context context, View overlay,
                                 RecyclerView colSrc, RecyclerView colGroup,
                                 RecyclerView colChannels, RecyclerView colGuide) {
        this.context = context;
        this.overlay = overlay;
        this.colSrc = colSrc;
        this.colGroup = colGroup;
        this.colChannels = colChannels;
        this.colGuide = colGuide;
        this.srcSub = overlay.findViewById(R.id.column_src_sub);
        this.groupSub = overlay.findViewById(R.id.column_group_sub);
        this.channelsSub = overlay.findViewById(R.id.column_channels_sub);
        this.guideSub = overlay.findViewById(R.id.column_guide_sub);
        this.hintView = overlay.findViewById(R.id.overlay_hint);

        SharedPreferences prefs = context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE);
        this.favourites = loadFavourites(prefs);

        // 四个 RecyclerView 必须各用**独立**的 LayoutManager 实例：
        // 同一个 LM 挂到多个 RecyclerView 会抛 IllegalStateException(LM 已 attached)。
        colSrc.setLayoutManager(new LinearLayoutManager(context, RecyclerView.VERTICAL, false));
        colGroup.setLayoutManager(new LinearLayoutManager(context, RecyclerView.VERTICAL, false));
        colChannels.setLayoutManager(new LinearLayoutManager(context, RecyclerView.VERTICAL, false));
        colGuide.setLayoutManager(new LinearLayoutManager(context, RecyclerView.VERTICAL, false));

        this.srcAdapter = new LiveColumnAdapter(context, pos -> {
            if (host != null) host.switchSource(pos);
        });
        this.groupAdapter = new LiveColumnAdapter(context, pos -> switchGroup(pos));
        // 点击/触屏走这里 —— 必须先把**显示下标**换算成**源内下标**：
        // 分类（⭐收藏 / 最近观看 / 任一分组）是频道表的投影，显示第 N 行不等于第 N 个频道。
        // 2026-12-04 真机反馈「点收藏里的频道，播出来的节目对不上」就是漏了这一步
        // （遥控器 OK 走 activate() 有换算，触屏/点击没有）。
        this.channelAdapter = new LiveColumnAdapter(context, pos -> {
            int orig = originalIndexOf(pos);
            if (orig >= 0 && host != null) host.switchChannel(orig);
        });
        this.guideAdapter = new LiveColumnAdapter(context, pos -> { /* M3 指南列 */ });
        // 频道列长按 = 切收藏（平板/触屏盒子没有 MENU 键，不给长按就根本收藏不了）
        channelAdapter.setOnRowLongClick(this::toggleCollectAt);
        colSrc.setAdapter(srcAdapter);
        colGroup.setAdapter(groupAdapter);
        colChannels.setAdapter(channelAdapter);
        colGuide.setAdapter(guideAdapter);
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
     * 浮层内临时提示（如「该源暂无可用频道」「已到最后一个频道」）。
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

    /** 提示位恢复默认文案（开浮层、临时提示到期时调用）。 */
    private void resetHint() {
        if (hintView == null) return;
        hintHandler.removeCallbacksAndMessages(null);
        hintView.setText(R.string.live_overlay_hint);
        hintView.setTextColor(ContextCompat.getColor(context, R.color.jc_text_tertiary));
    }

    // ============================ 开/关/切列 ============================

    /** 打开浮层：默认落频道列、聚焦当前频道行、刷新四列、顶部频道信息。 */
    public void open() {
        uiState.openOverlay();
        applyColumnWindow();
        resetHint(); // 上一次的临时提示不留到这次
        overlay.setVisibility(View.VISIBLE);
        refreshAll();
        // 默认落点：当前频道所在的**真实分组**（用户 2026-12-04：每次打开都停在空的
        // 「⭐ 我的收藏」，看不到正在播的频道）。刷新完分类后立刻改落点并重建频道列。
        selectCategoryForCurrentChannel();
        // 指南列在 refreshAll 里被清空，开关浮层不会触发 onChannelChanged，
        // 所以这里必须自己拉一次 —— 否则不切台直接开浮层，指南列永远是空的。
        refreshGuide();
        int proj = visibleChannels.indexOf(currentChannelIndex);
        focusChannelRow(proj >= 0 ? proj : 0);
    }

    /** 关闭浮层：清焦点 + GONE。 */
    public void close() {
        if (!isOpen()) return;
        View focused = overlay.findFocus();
        if (focused != null) focused.clearFocus();
        uiState.closeOverlay();
        overlay.setVisibility(View.GONE);
    }

    /** ←→ 横移当前列（不回绕，到头停住）。 */
    public void moveColumn(boolean right) {
        LiveKeyRouter.Column cur = toRouterColumn(uiState.currentColumn());
        LiveKeyRouter.Column next = LiveKeyRouter.moveColumn(cur, right);
        if (next == cur) return;
        uiState.setCurrentColumn(toLiveColumn(next));
        applyColumnWindow();
        focusCurrentColumn();
    }

    /** OK 执行当前列动作：作用在**当前焦点行**（无焦点时回退选中项）。 */
    public void activate() {
        switch (uiState.currentColumn()) {
            case SRC: if (host != null) host.switchSource(rowOf(srcAdapter)); break;
            case GROUP: switchGroup(rowOf(groupAdapter)); break;
            case CHANNELS: {
                int orig = originalIndexOf(rowOf(channelAdapter));
                if (orig >= 0 && host != null) host.switchChannel(orig);
                break;
            }
            case GUIDE: break; // M3 指南列：查看/切节目
        }
    }

    /** 频道列聚焦行切换收藏（MENU/INFO）：先取焦点行，刷新后把焦点还给同一行。 */
    public void toggleCollect() {
        if (uiState.currentColumn() != LiveUiState.Column.CHANNELS) return;
        toggleCollectAt(rowOf(channelAdapter));
    }

    /**
     * 按**显示下标**切换收藏（触屏长按直接给行号，不依赖焦点）。
     *
     * <p>遥控器路径进 {@link #toggleCollect()}（拿焦点行），触屏路径进这里。
     */
    private void toggleCollectAt(int displayPos) {
        int orig = originalIndexOf(displayPos);
        if (currentSourceId.isEmpty() || orig < 0) return;
        favourites.toggleCollect(currentSourceId, orig);
        persistFavourites();
        refreshChannel();
        refreshGroup();
        // 刷新会丢焦点：按**原始下标**在新投影里找回位置再补焦点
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
        refreshGroup();
    }

    /**
     * 切台/换源/切源后由宿主调用：同步当前源数据、刷新频道列与选中态、更新顶部信息。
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
        this.currentGroups = groups != null ? new ArrayList<>(groups) : new ArrayList<>();
        this.currentSourceIndex = sourceIndex;
        this.currentChannelIndex = channelIndex;
        this.currentTvgId = pick(tvgIds, channelIndex);
        this.currentTvgName = pick(tvgNames, channelIndex);
        srcAdapter.setCurrentIndex(sourceIndex);
        // 换源必须重建分类列：currentGroups 已经是新源的，但 categories/groupAdapter 还是旧源的，
        // 不重建会出现「组名是上个源的、频道是下个源的」，且 refreshChannel 按 currentCategoryPos
        // 拿旧分类的频道下标去投影新 titles，取到的是完全错位的频道（真机 2026-12-03 实测）。
        if (sourceChanged) {
            // 换源后分类列要重建（见下），且落点同样按新源的当前频道走：
            // 停在「⭐ 我的收藏」会让正在播的频道在频道列里都找不到。
            refreshGroup();
        }
        refreshChannel();
        if (sourceChanged) selectCategoryForCurrentChannel();
        if (isOpen()) applyColumnWindow();
        refreshGuide();
    }

    /** 观看结算（宿主在切台/退出时调用）：达门槛才计入，随即落盘。 */
    public void recordWatch(String sourceId, int channelIndex, long watchMs) {
        if (sourceId == null || sourceId.isEmpty()) return;
        favourites.recordWatch(sourceId, channelIndex, watchMs);
        persistFavourites();
        if (isOpen()) refreshGroup();
    }

    // ============================ 内部：刷新/焦点 ============================

    private void refreshAll() {
        srcAdapter.setRows(sourceNames, null);
        srcAdapter.setCurrentIndex(currentSourceIndex);
        refreshGroup();
        refreshChannel();
        guideAdapter.setRows(new ArrayList<>(), null);
        guideAdapter.setCurrentIndex(0);
    }

    /**
     * 归集分类列：⭐收藏 → 最近观看 → 真实分组（M4）。
     *
     * <p>收藏/最近观看只取**当前源**的条目并丢弃越界下标（源换过之后旧行号可能失效，
     * 宁缺勿错）。三者都为空时退化为「全部频道」，不出现空分类。
     */
    /**
     * 把分类列落点改到「当前频道所在的真实分组」，并重建频道列。
     *
     * <p>用户 2026-12-04 反馈：每次打开直播都停在「⭐ 我的收藏」，而那里是空的，
     * 正在播的频道在频道列里根本看不见。落点规则见
     * {@link LiveGrouping#defaultCategoryFor}（三级回退，不会停在空分类上）。
     *
     * <p>必须在 {@link #refreshGroup()} 之后调：它要用刚建好的 categories。
     */
    private void selectCategoryForCurrentChannel() {
        // 不要「pos 相同就早退」：换源时 currentCategoryPos 可能数值没变，但 categories /
        // 频道投影已经整表换过了 —— 早退会把**上一个源**的频道留在频道列里（错位）。
        int pos = LiveGrouping.defaultCategoryFor(categories, currentChannelIndex);
        currentCategoryPos = pos;
        groupAdapter.setCurrentIndex(pos);
        if (groupSub != null) groupSub.setText(String.valueOf(categories.size()));
        refreshChannel();
    }

    private void refreshGroup() {
        int n = currentTitles.size();

        Set<Integer> favs = new LinkedHashSet<>();
        for (int i = 0; i < n; i++) {
            if (favourites.isCollected(currentSourceId, i)) favs.add(i);
        }
        List<Integer> recents = new ArrayList<>();
        for (LiveFavourites.Recent r : favourites.recentList()) {
            if (currentSourceId.equals(r.sourceId)) recents.add(r.channelIndex);
        }

        categories = LiveGrouping.build(n, currentGroups, favs, recents);
        // 频道有数据但分组全空 → 分组列只剩「全部频道」。这条日志把「是不是数据没带 group」
        // 从猜测变成事实（2026-12-04 真机反馈「分组没显示」时的一线证据）。
        if (n > 0 && currentGroups.size() == n) {
            boolean anyGroup = false;
            for (String g : currentGroups) {
                if (g != null && !g.trim().isEmpty()) { anyGroup = true; break; }
            }
            if (!anyGroup) {
                Log.w(TAG, "频道 " + n + " 条但分组全空（服务端未给 group）: "
                        + currentTitles.get(0));
            }
        }

        List<String> names = new ArrayList<>();
        List<Boolean> stars = new ArrayList<>();
        for (LiveGrouping.Category c : categories) {
            names.add(c.name);
            stars.add(false);
        }
        groupAdapter.setRows(names, stars);

        // 分类数变化（收藏被清空/新增）后钳制选中项，避免指向不存在的行
        if (currentCategoryPos < 0 || currentCategoryPos >= categories.size()) currentCategoryPos = 0;
        groupAdapter.setCurrentIndex(currentCategoryPos);
        if (groupSub != null) groupSub.setText(String.valueOf(categories.size()));
    }

    /** 刷新频道列：按当前分类投影（不是整个源频道表）。 */
    private void refreshChannel() {
        List<String> titles = new ArrayList<>();
        List<Boolean> stars = new ArrayList<>();
        visibleChannels = new ArrayList<>();

        // 整表 notifyDataSetChanged 会重建所有行、把焦点弄丢。若刷新前这一列本来持有焦点
        // （触屏点行切台 / 遥控在频道列按 OK），刷新后要还给新的当前行 —— 否则会出现
        // 「播放的是 13 行，焦点环还停在 12 行」（真机 2026-12-03）。
        boolean hadFocus = colChannels.findFocus() != null;

        List<Integer> projection = projectionOf(currentCategoryPos);
        for (int orig : projection) {
            if (orig < 0 || orig >= currentTitles.size()) continue;
            visibleChannels.add(orig);
            titles.add(currentTitles.get(orig));
            stars.add(favourites.isCollected(currentSourceId, orig));
        }
        channelAdapter.setRows(titles, stars);

        // 空分类（⭐收藏 / 最近观看 刚清空或还没数据）也给一行说明，否则是一整列空白，
        // 看起来像坏了。这一行不可点（visibleChannels 为空 → originalIndexOf 返 -1）。
        if (visibleChannels.isEmpty()) {
            titles.add(hintForEmptyCategory());
            stars.add(false);
            channelAdapter.setRows(titles, stars);
            channelAdapter.setCurrentIndex(-1);
            if (channelsSub != null) channelsSub.setText(currentCategoryName());
            return;
        }

        // 当前频道若在本分类内则高亮它，否则高亮首行（不谎报「正在播」）
        int proj = visibleChannels.indexOf(currentChannelIndex);
        int currentRow = proj >= 0 ? proj : 0;
        channelAdapter.setCurrentIndex(currentRow);
        if (hadFocus && isOpen()) focusRowWhenReady(colChannels, currentRow);
        if (channelsSub != null) channelsSub.setText(currentCategoryName());
    }

    /** 空分类的引导文案（频道列只有这一行）。 */
    private String hintForEmptyCategory() {
        if (currentCategoryPos >= 0 && currentCategoryPos < categories.size()
                && categories.get(currentCategoryPos).favourites) {
            return "暂无收藏 · 长按频道即可收藏";
        }
        return "暂无最近观看 · 连续看满 30 分钟自动记录";
    }

    /** 当前分类名（列头副标用）；越界或名为空时返回空串，列头就留白。 */
    private String currentCategoryName() {
        if (currentCategoryPos >= 0 && currentCategoryPos < categories.size()) {
            String name = categories.get(currentCategoryPos).name;
            if (name != null && !name.isEmpty()) return name;
        }
        return "";
    }

    /** 取某分类的源内下标列表；分类越界退化为全部频道。 */
    private List<Integer> projectionOf(int categoryPos) {
        if (categoryPos >= 0 && categoryPos < categories.size()) {
            return categories.get(categoryPos).channelIndexes;
        }
        List<Integer> all = new ArrayList<>();
        for (int i = 0; i < currentTitles.size(); i++) all.add(i);
        return all;
    }

    /** 切分类：更新选中项并把频道列重投影到该分类（M4 起分类真正过滤频道列）。 */
    private void switchGroup(int groupPos) {
        if (groupPos < 0 || groupPos >= categories.size()) return;
        currentCategoryPos = groupPos;
        groupAdapter.setCurrentIndex(groupPos);
        refreshChannel();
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
        // 先给「加载中」占位：空着一整列看起来像坏了（2026-12-03 用户要求）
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
            // 用**下标**而不是频道名：同一源里可以有两个同名频道（「测试」「CCTV1」多份），
            // 按名字判会把 A 频道的节目单错当成 B 频道的（两者名字相同，守卫直接放行）。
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
        // 滚到当前节目（**异常路径兜底，正常情况不会触发**）。
        //
        // 服务端返回的 programs 已按「正在播 + 接下来 N 条」在请求时裁剪过，
        // 所以服务端 now 匹配得上时，当前档必然在首条（cur == 0，无需滚动）。
        // 但若服务器 now 匹配不上（节目已轮换、EPG 数据过期），buildRows 会回退
        // 本地时钟，这时首条可能已播完、当前档落在下方 —— 不滚就等于高亮在视野外。
        //
        // 早前这里的注释写成「指南列是一整天节目、当前档常在下方」，那个前提在
        // 「请求时裁剪」落地后就不成立了，已按实际口径更正。
        if (cur > 0 && colGuide != null) {
            final int target = cur;
            colGuide.post(() -> colGuide.scrollToPosition(target));
        }
    }

    private void clearGuide() {
        // 无数据也要告诉用户「是没节目单」而不是一片空白。
        // 两种来源在这里合流：源没配 epg_url（服务端直接回空）、该频道在节目单里匹配不上。
        setGuidePlaceholder("暂无节目单");
    }

    /** 指南列占位行（不可点：rows 与 currentIndex 分离，点下去 originalIndexOf 拿到的是 -1）。 */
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

    private void applyColumnWindow() {
        List<LiveKeyRouter.Column> vis =
                LiveColumns.visible(toRouterColumn(uiState.currentColumn()));
        setColumnVisible(colSrc, vis.contains(LiveKeyRouter.Column.SRC));
        setColumnVisible(colGroup, vis.contains(LiveKeyRouter.Column.GROUP));
        setColumnVisible(colChannels, vis.contains(LiveKeyRouter.Column.CHANNELS));
        setColumnVisible(colGuide, vis.contains(LiveKeyRouter.Column.GUIDE));
        applyColumnBackground();
    }

    /**
     * 列可见性落在**列容器**（wrap）上而不是 RecyclerView 上：
     * 列头 + 列表是一整块卡片（jc_live_column_bg），只隐藏列表会留下一块空壳。
     */
    private void setColumnVisible(RecyclerView v, boolean on) {
        if (v == null) return;
        View wrap = columnWrapOf(v);
        if (wrap == null) {
            v.setVisibility(on ? View.VISIBLE : View.GONE);
            return;
        }
        if ((wrap.getVisibility() == View.VISIBLE) == on) return;
        wrap.setVisibility(on ? View.VISIBLE : View.GONE);
        // GONE→VISIBLE 的同一帧里 RecyclerView 还没有子 View，显式请求一次布局，
        // 配合 focusRowWhenReady 的逐帧重试，焦点才能落到正确的行上。
        if (on) wrap.requestLayout();
    }

    /** 当前列的列底加深一层（UI 稿 .layer.current）+ 选中列加宽、其余收窄。 */
    private void applyColumnBackground() {
        LiveKeyRouter.Column cur = toRouterColumn(uiState.currentColumn());
        setColumnCurrent(colSrc, cur == LiveKeyRouter.Column.SRC);
        setColumnCurrent(colGroup, cur == LiveKeyRouter.Column.GROUP);
        setColumnCurrent(colChannels, cur == LiveKeyRouter.Column.CHANNELS);
        setColumnCurrent(colGuide, cur == LiveKeyRouter.Column.GUIDE);
        animateColumnWidths(cur);
    }

    private void setColumnCurrent(RecyclerView v, boolean current) {
        View wrap = columnWrapOf(v);
        if (wrap == null) return;
        wrap.setBackgroundResource(current
                ? R.drawable.jc_live_column_bg_current : R.drawable.jc_live_column_bg);
    }

    /**
     * 选中列加宽 / 未选中收窄（UI 稿漏掉的一条，2026-12-03 用户补要求）。
     *
     * <p>用一个 ValueAnimator 同时驱动四列权重，避免四个动画各跑各的、中途列宽总和不一致。
     * GONE 的列不参与布局，权重同步改成目标值即可（下次滑回窗口时直接就是对的宽度）。
     */
    private void animateColumnWidths(LiveKeyRouter.Column cur) {
        final RecyclerView[] views = { colSrc, colGroup, colChannels, colGuide };
        final LiveKeyRouter.Column[] order = {
                LiveKeyRouter.Column.SRC, LiveKeyRouter.Column.GROUP,
                LiveKeyRouter.Column.CHANNELS, LiveKeyRouter.Column.GUIDE };
        final float[] from = new float[views.length];
        final float[] to = new float[views.length];
        boolean changed = false;
        for (int i = 0; i < views.length; i++) {
            View wrap = columnWrapOf(views[i]);
            if (wrap == null || !(wrap.getLayoutParams() instanceof LinearLayout.LayoutParams)) {
                from[i] = to[i] = 1f;
                continue;
            }
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) wrap.getLayoutParams();
            from[i] = lp.weight;
            to[i] = order[i] == cur ? COL_WEIGHT_CURRENT : COL_WEIGHT_OTHER;
            if (Math.abs(from[i] - to[i]) > 0.001f) changed = true;
        }
        if (!changed) return;

        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(COL_WIDTH_ANIM_MS);
        anim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            for (int i = 0; i < views.length; i++) {
                View wrap = columnWrapOf(views[i]);
                if (wrap == null) continue;
                if (!(wrap.getLayoutParams() instanceof LinearLayout.LayoutParams)) continue;
                LinearLayout.LayoutParams lp =
                        (LinearLayout.LayoutParams) wrap.getLayoutParams();
                lp.weight = from[i] + (to[i] - from[i]) * t;
                wrap.setLayoutParams(lp);
            }
        });
        anim.start();
    }

    /** RecyclerView 的父容器即列卡片（activity_live_overlay.xml 的 column_*_wrap）。 */
    private static View columnWrapOf(RecyclerView v) {
        if (v == null) return null;
        android.view.ViewParent p = v.getParent();
        return p instanceof View ? (View) p : null;
    }

    private void focusChannelRow(int idx) {
        if (colChannels == null) return;
        colChannels.scrollToPosition(idx);
        focusRowWhenReady(colChannels, idx);
    }

    /** 聚焦当前列：频道列落当前频道行、源列落当前源行、分组列落已选行。 */
    private void focusCurrentColumn() {
        RecyclerView v = currentColumnView();
        if (v == null) return;
        int target;
        switch (uiState.currentColumn()) {
            case CHANNELS: {
                int proj = visibleChannels.indexOf(currentChannelIndex);
                target = proj >= 0 ? proj : 0;
                break;
            }
            case SRC: target = currentSourceIndex; break;
            case GROUP: target = Math.max(0, groupAdapter.currentIndex()); break;
            default: target = 0;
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
     * 「看得见但选不动」（2026-12-03 真机实测：←→ 横移列后源列/分组列无描边、上下键无效）。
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
            case GROUP: return colGroup;
            case CHANNELS: return colChannels;
            case GUIDE: return colGuide;
            default: return colChannels;
        }
    }

    private static LiveKeyRouter.Column toRouterColumn(LiveUiState.Column c) {
        switch (c) {
            case SRC: return LiveKeyRouter.Column.SRC;
            case GROUP: return LiveKeyRouter.Column.GROUP;
            case CHANNELS: return LiveKeyRouter.Column.CHANNELS;
            case GUIDE: return LiveKeyRouter.Column.GUIDE;
            default: return LiveKeyRouter.Column.CHANNELS;
        }
    }

    private static LiveUiState.Column toLiveColumn(LiveKeyRouter.Column c) {
        switch (c) {
            case SRC: return LiveUiState.Column.SRC;
            case GROUP: return LiveUiState.Column.GROUP;
            case CHANNELS: return LiveUiState.Column.CHANNELS;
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
