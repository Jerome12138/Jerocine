package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** LiveUiState UI 状态机单测（画面/浮层 + 当前列 + OSD）。 */
public class LiveUiStateTest {

    @Test public void startInPlaying() {
        assertEquals(LiveUiState.State.PLAYING, new LiveUiState().state());
    }

    @Test public void openOverlay_defaultsToChannelsColumn() {
        LiveUiState s = new LiveUiState();
        s.openOverlay();
        assertEquals(LiveUiState.State.OVERLAY, s.state());
        assertEquals(LiveUiState.Column.CHANNELS, s.currentColumn());
    }

    @Test public void moveColumn_updates() {
        LiveUiState s = new LiveUiState();
        s.openOverlay();
        s.setCurrentColumn(LiveUiState.Column.SRC);
        assertEquals(LiveUiState.Column.SRC, s.currentColumn());
        s.setCurrentColumn(LiveUiState.Column.GUIDE);
        assertEquals(LiveUiState.Column.GUIDE, s.currentColumn());
        s.closeOverlay();
        assertEquals(LiveUiState.State.PLAYING, s.state());
    }

    @Test public void osdShowsChannelNumber() {
        LiveUiState s = new LiveUiState();
        assertFalse(s.osdVisible());
        s.showChannelOsd(7, "CCTV-1");
        assertTrue(s.osdVisible());
        assertEquals(7, s.osdChannelNumber());
        assertEquals("CCTV-1", s.osdChannelName());
        s.hideOsd();
        assertFalse(s.osdVisible());
    }

    @Test public void osd_doesNotAffectOverlayState() {
        LiveUiState s = new LiveUiState();
        s.openOverlay();
        s.showChannelOsd(3, "X");
        assertEquals(LiveUiState.State.OVERLAY, s.state());
    }
}
