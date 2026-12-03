package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TimeZone;

import org.junit.Test;

/** LiveGuide 指南行构造单测（排序 / 当前高亮 / 坏数据丢弃 / 时区展示）。 */
public class LiveGuideTest {

    /** 固定 UTC 时区，避免测试结果随机器时区变化。 */
    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");

    private static LiveGuide.Programme p(String title, long start, long stop) {
        return new LiveGuide.Programme(title, start, stop);
    }

    @Test
    public void buildRows_sortsByStartAndLabelsTime() {
        // 1800-1900 与 1700-1730（乱序传入），应排成 17:00 在前
        List<LiveGuide.Programme> ps = Arrays.asList(
                p("新闻联播", 18 * 3600_000L, 19 * 3600_000L),
                p("体育新闻", 17 * 3600_000L, 17 * 3600_000L + 1800_000L));
        List<LiveGuide.Row> rows = LiveGuide.buildRows(ps, 0L, UTC);
        assertEquals(2, rows.size());
        assertEquals("17:00", rows.get(0).timeLabel);
        assertEquals("体育新闻", rows.get(0).title);
        assertEquals("18:00", rows.get(1).timeLabel);
    }

    @Test
    public void buildRows_marksCurrentOnlyInsideWindow() {
        List<LiveGuide.Programme> ps = Arrays.asList(
                p("A", 10 * 3600_000L, 11 * 3600_000L),
                p("B", 11 * 3600_000L, 12 * 3600_000L));
        // 11:30 → B 正在播
        List<LiveGuide.Row> rows = LiveGuide.buildRows(ps, 11 * 3600_000L + 1800_000L, UTC);
        assertFalse(rows.get(0).current);
        assertTrue(rows.get(1).current);
        assertEquals(1, LiveGuide.currentIndex(rows));
    }

    @Test
    public void buildRows_noCurrentInGap() {
        List<LiveGuide.Programme> ps = Arrays.asList(
                p("A", 10 * 3600_000L, 11 * 3600_000L),
                p("B", 13 * 3600_000L, 14 * 3600_000L));
        List<LiveGuide.Row> rows = LiveGuide.buildRows(ps, 12 * 3600_000L, UTC);
        assertEquals(-1, LiveGuide.currentIndex(rows));
        assertFalse(rows.get(0).current);
        assertFalse(rows.get(1).current);
    }

    @Test
    public void buildRows_dropsBadData() {
        List<LiveGuide.Programme> ps = Arrays.asList(
                p("", 1000, 2000),          // 无标题
                p("倒挂", 3000, 2000),       // stop <= start
                p("零长", 3000, 3000),       // stop == start
                null,
                p("正常", 4000, 5000));
        List<LiveGuide.Row> rows = LiveGuide.buildRows(ps, 0L, UTC);
        assertEquals(1, rows.size());
        assertEquals("正常", rows.get(0).title);
    }

    @Test
    public void buildRows_emptyInput() {
        assertTrue(LiveGuide.buildRows(null, 0L, UTC).isEmpty());
        assertTrue(LiveGuide.buildRows(new ArrayList<>(), 0L, UTC).isEmpty());
    }

    @Test
    public void buildRows_crossMidnightCurrent() {
        // 23:30 → 次日 00:30，次日 00:10 仍算当前（overlap 语义）
        long start = 23 * 3600_000L + 30 * 60_000L;
        long stop = 24 * 3600_000L + 30 * 60_000L;
        List<LiveGuide.Row> rows = LiveGuide.buildRows(
                Arrays.asList(p("午夜剧场", start, stop)), 24 * 3600_000L + 10 * 60_000L, UTC);
        assertEquals(1, rows.size());
        assertTrue(rows.get(0).current);
    }

    @Test
    public void buildRows_respectsGivenTimeZone() {
        // 10:00 UTC 在 +08:00 时区显示为 18:00
        List<LiveGuide.Row> rows = LiveGuide.buildRows(
                Arrays.asList(p("A", 10 * 3600_000L, 11 * 3600_000L)),
                0L, TimeZone.getTimeZone("GMT+08:00"));
        assertEquals("18:00", rows.get(0).timeLabel);
    }

    /** 边界：now 恰好等于 stopMs 时**不算**当前（区间左闭右开），否则两档节目会同时高亮。 */
    @Test
    public void buildRows_exactlyAtStopIsNotCurrent() {
        List<LiveGuide.Programme> ps = Arrays.asList(
                p("A", 10 * 3600_000L, 11 * 3600_000L),
                p("B", 11 * 3600_000L, 12 * 3600_000L));
        List<LiveGuide.Row> rows = LiveGuide.buildRows(ps, 11 * 3600_000L, UTC);
        // 11:00 整：A 结束、B 开始 ⇒ 只有 B 高亮
        assertFalse("A 在 stop 时刻不应仍算当前", rows.get(0).current);
        assertTrue("B 在 start 时刻应算当前", rows.get(1).current);
        assertEquals(1, LiveGuide.currentIndex(rows));
    }

    /** 边界：now 恰好等于 startMs 时算当前（左闭）。 */
    @Test
    public void buildRows_exactlyAtStartIsCurrent() {
        List<LiveGuide.Row> rows = LiveGuide.buildRows(
                Arrays.asList(p("A", 10 * 3600_000L, 11 * 3600_000L)), 10 * 3600_000L, UTC);
        assertTrue(rows.get(0).current);
    }

    @Test
    public void currentIndex_noRows() {
        assertEquals(-1, LiveGuide.currentIndex(null));
        assertEquals(-1, LiveGuide.currentIndex(new ArrayList<LiveGuide.Row>()));
    }

    /** 顶部信息条取当前节目名：命中返回节目名，无正在播/空表返回空串（不是 null）。 */
    @Test
    public void currentTitle_picksNowAndBlankOtherwise() {
        List<LiveGuide.Row> rows = LiveGuide.buildRows(
                Arrays.asList(
                        p("早间新闻", 9 * 3600_000L, 10 * 3600_000L),
                        p("午间新闻", 10 * 3600_000L, 11 * 3600_000L)),
                10 * 3600_000L, UTC);
        assertEquals("午间新闻", LiveGuide.currentTitle(rows));

        List<LiveGuide.Row> none = LiveGuide.buildRows(
                Arrays.asList(p("早间新闻", 9 * 3600_000L, 10 * 3600_000L)), 10 * 3600_000L, UTC);
        assertEquals("", LiveGuide.currentTitle(none));
        assertEquals("", LiveGuide.currentTitle(null));
        assertEquals("", LiveGuide.currentTitle(new ArrayList<LiveGuide.Row>()));
    }

    // ===== 采信服务端 now（端侧时钟可能不准）=====

    /**
     * 端侧时钟落后时，必须按服务端下发的 now 高亮，而不是按本地时间算。
     * 场景：节目单 11:00 那档在播（服务端算的），但机顶盒时钟还停在 10:30。
     */
    @Test
    public void buildRows_prefersServerNowOverLocalClock() {
        List<LiveGuide.Programme> ps = Arrays.asList(
                p("A", 10 * 3600_000L, 11 * 3600_000L),
                p("B", 11 * 3600_000L, 12 * 3600_000L));
        // 本地时钟 10:30 → 按本地会高亮 A；服务端说现在在播 B
        LiveGuide.Programme serverNow = p("B", 11 * 3600_000L, 12 * 3600_000L);
        List<LiveGuide.Row> rows = LiveGuide.buildRows(ps, 10 * 3600_000L + 1800_000L, UTC, serverNow);

        assertEquals(2, rows.size());
        assertFalse("本地时钟指向的 A 不该高亮", rows.get(0).current);
        assertTrue("应采信服务端 now（B）", rows.get(1).current);
        assertEquals("B", LiveGuide.currentTitle(rows));
    }

    /** 服务端 now 不在列表里（节目已轮换）→ 回退本地时钟，不能两个都不高亮。 */
    @Test
    public void buildRows_fallsBackToLocalWhenServerNowMissing() {
        List<LiveGuide.Programme> ps = Arrays.asList(
                p("A", 10 * 3600_000L, 11 * 3600_000L),
                p("B", 11 * 3600_000L, 12 * 3600_000L));
        LiveGuide.Programme staleNow = p("已下架", 9 * 3600_000L, 10 * 3600_000L);
        List<LiveGuide.Row> rows = LiveGuide.buildRows(ps, 10 * 3600_000L + 1800_000L, UTC, staleNow);

        assertTrue("回退本地时钟：A 在播", rows.get(0).current);
        assertFalse(rows.get(1).current);
    }

    /** 传 null = 旧行为（纯本地时钟），保证既有调用方语义不变。 */
    @Test
    public void buildRows_nullServerNowUsesLocalClock() {
        List<LiveGuide.Programme> ps = Arrays.asList(p("A", 10 * 3600_000L, 11 * 3600_000L));
        List<LiveGuide.Row> rows = LiveGuide.buildRows(ps, 10 * 3600_000L + 1000, UTC, null);
        assertTrue(rows.get(0).current);
    }
}
