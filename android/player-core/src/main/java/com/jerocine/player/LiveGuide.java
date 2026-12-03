package com.jerocine.player;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 直播节目指南行构造（纯逻辑，无 Android 依赖，JVM 可测）。
 *
 * <p>口径（对齐 UI 稿）：**时间在行间隙、行只显示节目名、当前节目高亮**。
 * 因此每行的 `timeLabel` 是该节目的开始时刻（本地时区 HH:mm），节目名单独一列。
 *
 * <p>时间一律用 epoch 毫秒比较（服务端已把 XMLTV 的 "…… +0800" 归一为绝对时间），
 * 只有格式化这一层才转本地时区 —— 避免「按 UTC 比较、按本地展示」导致的错行。
 */
public final class LiveGuide {

    /** 一条指南行。 */
    public static final class Row {
        /** 节目开始时刻标签（HH:mm，本地时区）。 */
        public final String timeLabel;
        public final String title;
        /** 是否正在播出（startMs <= now < stopMs）。 */
        public final boolean current;

        Row(String timeLabel, String title, boolean current) {
            this.timeLabel = timeLabel;
            this.title = title;
            this.current = current;
        }
    }

    /** 一条节目（与接口 JSON 的 programs[] 对应）。 */
    public static final class Programme {
        public final String title;
        public final long startMs;
        public final long stopMs;

        public Programme(String title, long startMs, long stopMs) {
            this.title = title;
            this.startMs = startMs;
            this.stopMs = stopMs;
        }
    }

    private LiveGuide() {}

    /**
     * 构造指南行。
     *
     * <p>丢弃坏数据而不是猜：无标题、stop <= start 一律跳过（宁缺勿错）。
     * 输入按开始时间升序（服务端已排序，这里再排一次以防上游变更）。
     *
     * @param programmes 节目列表（可空）
     * @param nowMs      当前时刻（epoch ms）
     * @param tz         展示时区（传 null 用系统默认）
     */
    public static List<Row> buildRows(List<Programme> programmes, long nowMs, TimeZone tz) {
        List<Row> out = new ArrayList<>();
        if (programmes == null || programmes.isEmpty()) return out;

        List<Programme> sorted = new ArrayList<>();
        for (Programme p : programmes) {
            if (p == null) continue;
            if (p.title == null || p.title.trim().isEmpty()) continue;
            if (p.stopMs <= p.startMs) continue;
            sorted.add(p);
        }
        sorted.sort((a, b) -> Long.compare(a.startMs, b.startMs));

        SimpleDateFormat fmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
        fmt.setTimeZone(tz != null ? tz : TimeZone.getDefault());

        for (Programme p : sorted) {
            boolean current = p.startMs <= nowMs && nowMs < p.stopMs;
            out.add(new Row(fmt.format(new Date(p.startMs)), p.title.trim(), current));
        }
        return out;
    }

    /** 当前节目的下标（无则 -1）。用于「打开浮层时把指南列滚到正在播」。 */
    public static int currentIndex(List<Row> rows) {
        if (rows == null) return -1;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).current) return i;
        }
        return -1;
    }

    /** 当前节目名（无正在播出/空表返回空串）—— 顶部信息条用。 */
    public static String currentTitle(List<Row> rows) {
        int i = currentIndex(rows);
        return i >= 0 ? rows.get(i).title : "";
    }
}
