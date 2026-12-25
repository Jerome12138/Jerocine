package com.jerocine.player;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** 低配(LITE)分档(2026-12-25): 源测速并发 FULL=4 → LITE=2。 */
public class SourceProbeParallelTest {

    @Test
    public void maxParallel_tiered() {
        assertEquals(4, SourceProbeHelper.maxParallelFor(false));
        assertEquals(2, SourceProbeHelper.maxParallelFor(true));
    }
}
