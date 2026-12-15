package com.jerocine.player.data;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 直播收藏 / 最近观看（本地，直播专用）。纯逻辑可测，不依赖 Android。
 *
 * <p>键 = 「源ID#频道行号」( {@link #key} )。持久化由 Activity 用 SharedPreferences 落盘/加载，
 * 本类只持有内存态。云端记忆列为未来扩展(M4)。
 *
 * <ul>
 *   <li>收藏：toggleCollect 切换，isCollected 查询；</li>
 *   <li>最近观看：recordWatch 按连续观看时长判定，仅 ≥ {@link #WATCH_THRESHOLD_MS} 才计入，
 *       去重后按时间倒序，上限 {@link #RECENT_MAX}。</li>
 * </ul>
 */
public final class LiveFavourites {

    /** 连续观看计入门槛：30 分钟（含边界）。 */
    public static final long WATCH_THRESHOLD_MS = 30 * 60 * 1000L;

    /** 最近观看上限：10 个。 */
    public static final int RECENT_MAX = 10;

    /** 一条最近观看记录。 */
    public static final class Recent {
        public final String sourceId;
        public final int channelIndex;
        public final long ts;
        public Recent(String sourceId, int channelIndex, long ts) {
            this.sourceId = sourceId;
            this.channelIndex = channelIndex;
            this.ts = ts;
        }
    }

    private final List<String> collectKeys = new ArrayList<>();
    private final List<Recent> recent = new ArrayList<>();

    /** 稳定键：源ID + 频道行号。 */
    public static String key(String sourceId, int channelIndex) {
        return sourceId + "#" + channelIndex;
    }

    public synchronized boolean isCollected(String sourceId, int channelIndex) {
        return collectKeys.contains(key(sourceId, channelIndex));
    }

    public synchronized void toggleCollect(String sourceId, int channelIndex) {
        String k = key(sourceId, channelIndex);
        if (collectKeys.contains(k)) collectKeys.remove(k);
        else collectKeys.add(k);
    }

    /**
     * 记录一次观看：仅当连续时长 ≥ 门槛才计入；去重后置顶，超上限挤掉最早。
     *
     * @param watchMs 本次连续观看时长（毫秒）
     */
    public synchronized void recordWatch(String sourceId, int channelIndex, long watchMs) {
        if (watchMs < WATCH_THRESHOLD_MS) return;
        String k = key(sourceId, channelIndex);
        // 2026-12-05: Collection#removeIf 是 API 24+，minSdk 21 上 Android 6 会崩。
        // 迭代器 remove 是 API 1，逐条等价。
        for (Iterator<Recent> it = recent.iterator(); it.hasNext(); ) {
            Recent r = it.next();
            if (key(r.sourceId, r.channelIndex).equals(k)) it.remove();
        }
        recent.add(0, new Recent(sourceId, channelIndex, System.currentTimeMillis()));
        while (recent.size() > RECENT_MAX) recent.remove(recent.size() - 1);
    }

    /**
     * 从持久化恢复一条最近观看：**不校验时长门槛**（当初已过门槛才落盘），
     * 按 ts 倒序插回、同键去重、超上限挤掉最早。
     */
    public synchronized void restoreRecent(String sourceId, int channelIndex, long ts) {
        if (sourceId == null || sourceId.isEmpty()) return;
        String k = key(sourceId, channelIndex);
        // 2026-12-05: Collection#removeIf 是 API 24+，minSdk 21 上 Android 6 会崩。
        for (Iterator<Recent> it = recent.iterator(); it.hasNext(); ) {
            Recent r = it.next();
            if (key(r.sourceId, r.channelIndex).equals(k)) it.remove();
        }
        int at = 0;
        while (at < recent.size() && recent.get(at).ts >= ts) at++;
        recent.add(at, new Recent(sourceId, channelIndex, ts));
        while (recent.size() > RECENT_MAX) recent.remove(recent.size() - 1);
    }

    public synchronized boolean recentContains(String sourceId, int channelIndex) {
        String k = key(sourceId, channelIndex);
        for (Recent r : recent) {
            if (key(r.sourceId, r.channelIndex).equals(k)) return true;
        }
        return false;
    }

    public synchronized int recentSize() { return recent.size(); }

    public synchronized Recent recentAt(int i) { return recent.get(i); }

    public synchronized List<Recent> recentList() { return new ArrayList<>(recent); }

    public synchronized List<String> collectList() { return new ArrayList<>(collectKeys); }
}
