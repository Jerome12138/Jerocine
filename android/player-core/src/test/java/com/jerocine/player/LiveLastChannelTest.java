package com.jerocine.player;

import static org.junit.Assert.assertEquals;

import com.jerocine.player.data.LiveLastChannel;

import org.junit.Test;

/** LiveLastChannel 钳制与工具单测（进入直接跳的入口，边界须锁定）。 */
public class LiveLastChannelTest {

    @Test public void clampChannel_normalInRange() {
        assertEquals(3, LiveLastChannel.clampChannel(3, 5));
    }

    @Test public void clampChannel_negative() {
        assertEquals(0, LiveLastChannel.clampChannel(-1, 5));
    }

    @Test public void clampChannel_belowLast() {
        assertEquals(4, LiveLastChannel.clampChannel(10, 5));
    }

    @Test public void clampChannel_exactLast() {
        assertEquals(4, LiveLastChannel.clampChannel(4, 5));
    }

    @Test public void clampChannel_emptyTable() {
        assertEquals(0, LiveLastChannel.clampChannel(3, 0));
    }

    @Test public void clampChannel_negativeOnEmpty() {
        assertEquals(0, LiveLastChannel.clampChannel(-1, 0));
    }

    @Test public void prefsName_stable() {
        assertEquals("live_last", LiveLastChannel.prefsName());
    }
}
