package com.jerocine.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.TextView;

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

    private static final String FAV_PREFS = "live_favourites";

    private final Context context;
    private final View overlay;
    private final TextView infoBar;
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
    private String currentResolution = "";

    /** 分类列（⭐收藏 / 最近观看 / 真实分组），由 {@link LiveGrouping} 归集。 */
    private List<LiveGrouping.Category> categories = new ArrayList<>();
    /** 频道列当前投影：显示下标 → 源内原始下标。空表示显示全部。 */
    private List<Integer> visibleChannels = new ArrayList<>();
    /** 当前选中的分类下标（分组列）。 */
    private int currentCategoryPos;

    /** 接口根（到 /api/v1）；空 = 不拉 EPG（指南列不渲染）。 */
    private String apiBase = "";
    /** 当前频道的在播节目名（EPG now）；空 = 无节目单，信息条不追加该段。 */
    private String currentProgramme = "";
    /** EPG 拉取器（宿主注入；null 时指南列不渲染）。 */
    private LiveEpgClient epgClient;
    /** 当前频道的 EPG 匹配线索。 */
    private String currentTvgId = "";
    private String currentTvgName = "";

    public LiveOverlayController(Context context, View overlay, TextView infoBar,
                                 RecyclerView colSrc, RecyclerView colGroup,
                                 RecyclerView colChannels, RecyclerView colGuide) {
        this.context = context;
        this.overlay = overlay;
        this.infoBar = infoBar;
        this.colSrc = colSrc;
        this.colGroup = colGroup;
        this.colChannels = colChannels;
        this.colGuide = colGuide;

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
        this.channelAdapter = new LiveColumnAdapter(context, pos -> {
            if (host != null) host.switchChannel(pos);
        });
        this.guideAdapter = new LiveColumnAdapter(context, pos -> { /* M3 指南列 */ });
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

    // ============================ 开/关/切列 ============================

    /** 打开浮层：默认落频道列、聚焦当前频道行、刷新四列、顶部频道信息。 */
    public void open() {
        uiState.openOverlay();
        applyColumnWindow();
        overlay.setVisibility(View.VISIBLE);
        refreshAll();
        int proj = visibleChannels.indexOf(currentChannelIndex);
        focusChannelRow(proj >= 0 ? proj : 0);
        updateInfoBar();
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
        int displayPos = rowOf(channelAdapter);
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
        refreshGroup();
    }

    /**
     * 切台/换源/切源后由宿主调用：同步当前源数据、刷新频道列与选中态、更新顶部信息。
     */
    public void onChannelChanged(String sourceId, List<String> titles, List<String> groups,
                                 int sourceIndex, int channelIndex, String resolution) {
        onChannelChanged(sourceId, titles, groups, null, null, sourceIndex, channelIndex, resolution);
    }

    /** 带 EPG 线索的版本（tvgIds/tvgNames 与 titles 等长，可空）。 */
    public void onChannelChanged(String sourceId, List<String> titles, List<String> groups,
                                 List<String> tvgIds, List<String> tvgNames,
                                 int sourceIndex, int channelIndex, String resolution) {
        boolean sourceChanged = !this.currentSourceId.equals(sourceId == null ? "" : sourceId);
        this.currentSourceId = sourceId == null ? "" : sourceId;
        this.currentTitles = titles != null ? new ArrayList<>(titles) : new ArrayList<>();
        this.currentGroups = groups != null ? new ArrayList<>(groups) : new ArrayList<>();
        if (sourceChanged) currentCategoryPos = 0; // 换源后分类回到 ⭐收藏/首项
        this.currentSourceIndex = sourceIndex;
        this.currentChannelIndex = channelIndex;
        this.currentResolution = resolution == null ? "" : resolution;
        this.currentTvgId = pick(tvgIds, channelIndex);
        this.currentTvgName = pick(tvgNames, channelIndex);
        srcAdapter.setCurrentIndex(sourceIndex);
        refreshChannel();
        updateInfoBar();
        if (isOpen()) applyColumnWindow();
        refreshGuide();
    }

    /** 分辨率变化（宿主 onVideoSizeChanged 推送）：只在变化时刷新顶部信息。 */
    public void setResolution(String resolution) {
        String r = resolution == null ? "" : resolution;
        if (r.equals(currentResolution)) return;
        this.currentResolution = r;
        if (isOpen()) updateInfoBar();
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
    }

    /** 刷新频道列：按当前分类投影（不是整个源频道表）。 */
    private void refreshChannel() {
        List<String> titles = new ArrayList<>();
        List<Boolean> stars = new ArrayList<>();
        visibleChannels = new ArrayList<>();

        List<Integer> projection = projectionOf(currentCategoryPos);
        for (int orig : projection) {
            if (orig < 0 || orig >= currentTitles.size()) continue;
            visibleChannels.add(orig);
            titles.add(currentTitles.get(orig));
            stars.add(favourites.isCollected(currentSourceId, orig));
        }
        channelAdapter.setRows(titles, stars);

        // 当前频道若在本分类内则高亮它，否则高亮首行（不谎报「正在播」）
        int proj = visibleChannels.indexOf(currentChannelIndex);
        channelAdapter.setCurrentIndex(proj >= 0 ? proj : 0);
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
        // 先清在播节目：EPG 是异步的，回来前不能挂着上一个频道的节目名
        currentProgramme = "";
        updateInfoBar();
        if (epgClient == null || apiBase.isEmpty() || currentSourceId.isEmpty()) {
            clearGuide();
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
        currentProgramme = LiveGuide.currentTitle(rows);
        updateInfoBar();
    }

    private void clearGuide() {
        guideAdapter.setRows(new ArrayList<>(), null);
        guideAdapter.setCurrentIndex(0);
        currentProgramme = "";
        updateInfoBar();
    }

    /** 显示下标 → 源内原始下标（越界返回 -1）。 */
    private int originalIndexOf(int displayPos) {
        if (displayPos < 0 || displayPos >= visibleChannels.size()) return -1;
        return visibleChannels.get(displayPos);
    }

    private void updateInfoBar() {
        if (infoBar == null) return;
        if (currentTitles.isEmpty()) { infoBar.setVisibility(View.GONE); return; }
        String name = currentChannelIndex >= 0 && currentChannelIndex < currentTitles.size()
                ? currentTitles.get(currentChannelIndex) : "";
        if (name.isEmpty()) name = "频道 " + (currentChannelIndex + 1);
        StringBuilder sb = new StringBuilder(name);
        if (!currentProgramme.isEmpty()) sb.append(" · ").append(currentProgramme);
        if (!currentResolution.isEmpty()) sb.append(" · ").append(currentResolution);
        infoBar.setText(sb.toString());
        infoBar.setVisibility(View.VISIBLE);
    }

    private void applyColumnWindow() {
        List<LiveKeyRouter.Column> vis =
                LiveColumns.visible(toRouterColumn(uiState.currentColumn()));
        setColumnVisible(colSrc, vis.contains(LiveKeyRouter.Column.SRC));
        setColumnVisible(colGroup, vis.contains(LiveKeyRouter.Column.GROUP));
        setColumnVisible(colChannels, vis.contains(LiveKeyRouter.Column.CHANNELS));
        setColumnVisible(colGuide, vis.contains(LiveKeyRouter.Column.GUIDE));
    }

    private void setColumnVisible(RecyclerView v, boolean on) {
        if (v != null) v.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    private void focusChannelRow(int idx) {
        if (colChannels == null) return;
        colChannels.scrollToPosition(idx);
        colChannels.post(() -> {
            RecyclerView.ViewHolder vh = colChannels.findViewHolderForAdapterPosition(idx);
            if (vh != null) vh.itemView.requestFocus();
        });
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
        final int pos = target;
        v.scrollToPosition(pos);
        v.post(() -> {
            RecyclerView.ViewHolder vh = v.findViewHolderForAdapterPosition(pos);
            if (vh != null) vh.itemView.requestFocus();
        });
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
