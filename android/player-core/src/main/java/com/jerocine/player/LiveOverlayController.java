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
import java.util.List;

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
    private int currentSourceIndex;
    private int currentChannelIndex;
    private String currentResolution = "";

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
        focusChannelRow(currentChannelIndex);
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
            case CHANNELS: if (host != null) host.switchChannel(rowOf(channelAdapter)); break;
            case GUIDE: break; // M3 指南列：查看/切节目
        }
    }

    /** 频道列聚焦行切换收藏（MENU/INFO）：先取焦点行，刷新后把焦点还给同一行。 */
    public void toggleCollect() {
        if (uiState.currentColumn() != LiveUiState.Column.CHANNELS) return;
        int pos = rowOf(channelAdapter);
        if (currentSourceId.isEmpty() || pos < 0 || pos >= currentTitles.size()) return;
        favourites.toggleCollect(currentSourceId, pos);
        persistFavourites();
        refreshChannel();
        refreshGroup();
        focusChannelRow(pos); // 刷新会丢焦点，这里补回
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
    public void onChannelChanged(String sourceId, List<String> titles,
                                 int sourceIndex, int channelIndex, String resolution) {
        this.currentSourceId = sourceId;
        this.currentTitles = titles != null ? new ArrayList<>(titles) : new ArrayList<>();
        this.currentSourceIndex = sourceIndex;
        this.currentChannelIndex = channelIndex;
        this.currentResolution = resolution == null ? "" : resolution;
        srcAdapter.setCurrentIndex(sourceIndex);
        refreshChannel();
        updateInfoBar();
        if (isOpen()) applyColumnWindow();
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

    private void refreshGroup() {
        // M1：⭐收藏 / 最近观看 / 全部频道（真实频道分组来自 group-title，M4 扩展；
        // 收藏/最近观看的过滤语义也留到 M4，本迭代只保证列与选中态正确）。
        List<String> names = new ArrayList<>();
        List<Boolean> stars = new ArrayList<>();
        names.add("⭐ 我的收藏"); stars.add(false);
        names.add("最近观看"); stars.add(false);
        names.add("全部频道"); stars.add(false);
        groupAdapter.setRows(names, stars);
        groupAdapter.setCurrentIndex(0);
    }

    private void refreshChannel() {
        List<Boolean> stars = new ArrayList<>();
        for (int i = 0; i < currentTitles.size(); i++) {
            stars.add(favourites.isCollected(currentSourceId, i));
        }
        channelAdapter.setRows(currentTitles, stars);
        channelAdapter.setCurrentIndex(currentChannelIndex);
    }

    /** 切分组（M1：各分组暂同源频道表，仅更新选中态；分组语义 M4 扩展）。 */
    private void switchGroup(int groupPos) {
        groupAdapter.setCurrentIndex(groupPos);
    }

    private void updateInfoBar() {
        if (infoBar == null) return;
        if (currentTitles.isEmpty()) { infoBar.setVisibility(View.GONE); return; }
        String name = currentChannelIndex >= 0 && currentChannelIndex < currentTitles.size()
                ? currentTitles.get(currentChannelIndex) : "";
        if (name.isEmpty()) name = "频道 " + (currentChannelIndex + 1);
        infoBar.setText(name + " · " + currentResolution);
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
            case CHANNELS: target = currentChannelIndex; break;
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
