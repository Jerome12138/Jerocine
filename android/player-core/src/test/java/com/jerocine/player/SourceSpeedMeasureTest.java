package com.jerocine.player;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 源测速口径（2026-12-28, 与 web usePlaySpeedTest 同步）:
 * 「读中间分片采样字节的耗时 → 按 Content-Length 外推整片 → 按片长归一到每 5 秒内容 → 展示折每秒」。
 */
public class SourceSpeedMeasureTest {

    /** 完整下载（total 未知/-1 或等于已读字节）→ 不放大。 */
    @Test
    public void normalize_fullRead_noExtrapolation() {
        // 4.0s 的片 200ms 下完 → 每 5s 内容 = 200*5/4 = 250ms
        assertEquals(250L, SourceSpeedMeasure.normalize(200, 500_000, 500_000, 4.0));
        assertEquals(250L, SourceSpeedMeasure.normalize(200, 500_000, -1, 4.0));
        // 无片长（0/负）→ 按 5s 一片（不折算）
        assertEquals(200L, SourceSpeedMeasure.normalize(200, 64_000, 64_000, 0.0));
        assertEquals(200L, SourceSpeedMeasure.normalize(200, 64_000, 64_000, -1.0));
    }

    /** 只读了采样字节（Content-Length 更大）→ 按比例外推整片耗时。 */
    @Test
    public void normalize_partialRead_extrapolatesByContentLength() {
        // 读 256KB 用 500ms，整片 1MB → 整片 2000ms；片长 8s → 每 5s 内容 = 2000*5/8 = 1250ms
        long v = SourceSpeedMeasure.normalize(500, 256 * 1024, 1024 * 1024, 8.0);
        assertEquals(1250L, v);
        // 同吞吐下：片短(2s)的源归一值更大（每 5 秒要下更多片）= 更没余量
        long shortSeg = SourceSpeedMeasure.normalize(500, 256 * 1024, 1024 * 1024, 2.0);
        assertEquals(5000L, shortSeg);
    }

    /** 一个字节都没读到 → -1（测速失败）。下限 1ms（不会出现 0）。 */
    @Test
    public void normalize_zeroBytes_isFailure_andFloorOne() {
        assertEquals(-1L, SourceSpeedMeasure.normalize(500, 0, 1000, 4.0));
        assertEquals(1L, SourceSpeedMeasure.normalize(0, 100, 100, 5.0));
    }

    /** 取「靠中间的一片」（同 web floor(n/2)）。 */
    @Test
    public void pickMiddle() {
        assertNull(SourceSpeedMeasure.pickMiddle(null));
        assertNull(SourceSpeedMeasure.pickMiddle(new ArrayList<String>()));
        assertEquals("b", SourceSpeedMeasure.pickMiddle(Arrays.asList("a", "b", "c")));
        assertEquals("c", SourceSpeedMeasure.pickMiddle(Arrays.asList("a", "b", "c", "d")));
        List<String> one = Arrays.asList("only");
        assertEquals("only", SourceSpeedMeasure.pickMiddle(one));
    }

    /** 展示折算到每秒并简写: 1048（每5秒）→ 210ms；≥1000ms 显示 x.xs。 */
    @Test
    public void label_perSecond() {
        assertEquals("210ms", SourceSpeedMeasure.label(1048L));
        assertEquals("100ms", SourceSpeedMeasure.label(500L));
        assertEquals("1ms", SourceSpeedMeasure.label(1L));
        assertEquals("1ms", SourceSpeedMeasure.label(2L));
        // ≥1000ms 每秒 → 秒（一位小数）
        assertEquals("1.0s", SourceSpeedMeasure.label(5000L));
        assertEquals("1.3s", SourceSpeedMeasure.label(6526L));
        assertEquals("999ms", SourceSpeedMeasure.label(4995L));
    }

    // 2026-12-29 当前源延后测速: 非当前源保持原序在前, 当前源排最后
    @Test
    public void probeOrder_currentLast() {
        assertArrayEquals(new int[]{0, 1, 3, 2}, SourceSpeedMeasure.probeOrder(4, 2));
        assertArrayEquals(new int[]{1, 2, 3, 0}, SourceSpeedMeasure.probeOrder(4, 0));
        assertArrayEquals(new int[]{0, 1, 2}, SourceSpeedMeasure.probeOrder(3, 2));
    }

    @Test
    public void probeOrder_noCurrentKeepsOriginalOrder() {
        assertArrayEquals(new int[]{0, 1, 2}, SourceSpeedMeasure.probeOrder(3, -1));
        assertArrayEquals(new int[]{0, 1, 2}, SourceSpeedMeasure.probeOrder(3, 9));
        assertEquals(0, SourceSpeedMeasure.probeOrder(0, 0).length);
    }
}
