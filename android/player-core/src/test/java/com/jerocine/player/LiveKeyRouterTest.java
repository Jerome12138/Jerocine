package com.jerocine.player;

import static org.junit.Assert.assertEquals;

import android.view.KeyEvent;

import org.junit.Test;

/** LiveKeyRouter 键位路由单测（画面态/浮层态 × 四列 × 各键）。 */
public class LiveKeyRouterTest {

    private static LiveKeyRouter.Column col(String name) {
        switch (name) {
            case "SRC": return LiveKeyRouter.Column.SRC;
            case "GROUP": return LiveKeyRouter.Column.GROUP;
            case "CHANNELS": return LiveKeyRouter.Column.CHANNELS;
            case "GUIDE": return LiveKeyRouter.Column.GUIDE;
            default: throw new IllegalArgumentException(name);
        }
    }

    @Test public void playing_up_down_zapsChannel() {
        assertEquals(LiveKeyRouter.Action.ZAP_PREV,
                LiveKeyRouter.route(LiveKeyRouter.State.PLAYING, col("CHANNELS"),
                        KeyEvent.KEYCODE_DPAD_UP));
        assertEquals(LiveKeyRouter.Action.ZAP_NEXT,
                LiveKeyRouter.route(LiveKeyRouter.State.PLAYING, col("CHANNELS"),
                        KeyEvent.KEYCODE_DPAD_DOWN));
    }

    @Test public void playing_ok_opensOverlay() {
        assertEquals(LiveKeyRouter.Action.OPEN_OVERLAY,
                LiveKeyRouter.route(LiveKeyRouter.State.PLAYING, col("CHANNELS"),
                        KeyEvent.KEYCODE_DPAD_CENTER));
    }

    @Test public void playing_leftRight_zapNotSource() {
        // 2026-12-03 定稿：画面态 ←→ 与 ↑↓ 一样切台；换源只在浮层源列按 OK
        assertEquals(LiveKeyRouter.Action.ZAP_PREV,
                LiveKeyRouter.route(LiveKeyRouter.State.PLAYING, col("CHANNELS"),
                        KeyEvent.KEYCODE_DPAD_LEFT));
        assertEquals(LiveKeyRouter.Action.ZAP_NEXT,
                LiveKeyRouter.route(LiveKeyRouter.State.PLAYING, col("CHANNELS"),
                        KeyEvent.KEYCODE_DPAD_RIGHT));
    }

    @Test public void playing_back_exits() {
        assertEquals(LiveKeyRouter.Action.EXIT,
                LiveKeyRouter.route(LiveKeyRouter.State.PLAYING, col("CHANNELS"),
                        KeyEvent.KEYCODE_BACK));
    }

    @Test public void playing_mediaPlayPause() {
        assertEquals(LiveKeyRouter.Action.PLAY_PAUSE,
                LiveKeyRouter.route(LiveKeyRouter.State.PLAYING, col("CHANNELS"),
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
    }

    @Test public void overlay_leftRight_moveColumn() {
        assertEquals(LiveKeyRouter.Action.MOVE_COLUMN_LEFT,
                LiveKeyRouter.route(LiveKeyRouter.State.OVERLAY, col("CHANNELS"),
                        KeyEvent.KEYCODE_DPAD_LEFT));
        assertEquals(LiveKeyRouter.Action.MOVE_COLUMN_RIGHT,
                LiveKeyRouter.route(LiveKeyRouter.State.OVERLAY, col("CHANNELS"),
                        KeyEvent.KEYCODE_DPAD_RIGHT));
    }

    @Test public void overlay_upDown_navigateNotZap() {
        // 浮层态 ↑↓ 不切台，交 RecyclerView 焦点导航（路由返回 NONE）
        assertEquals(LiveKeyRouter.Action.NONE,
                LiveKeyRouter.route(LiveKeyRouter.State.OVERLAY, col("CHANNELS"),
                        KeyEvent.KEYCODE_DPAD_UP));
        assertEquals(LiveKeyRouter.Action.NONE,
                LiveKeyRouter.route(LiveKeyRouter.State.OVERLAY, col("CHANNELS"),
                        KeyEvent.KEYCODE_DPAD_DOWN));
    }

    @Test public void overlay_ok_activate() {
        assertEquals(LiveKeyRouter.Action.OK_ACTIVATE,
                LiveKeyRouter.route(LiveKeyRouter.State.OVERLAY, col("CHANNELS"),
                        KeyEvent.KEYCODE_DPAD_CENTER));
    }

    @Test public void overlay_menu_collectInChannelColumn() {
        assertEquals(LiveKeyRouter.Action.COLLECT_TOGGLE,
                LiveKeyRouter.route(LiveKeyRouter.State.OVERLAY, col("CHANNELS"),
                        KeyEvent.KEYCODE_MENU));
        assertEquals(LiveKeyRouter.Action.CLOSE,
                LiveKeyRouter.route(LiveKeyRouter.State.OVERLAY, col("SRC"),
                        KeyEvent.KEYCODE_MENU));
    }

    @Test public void overlay_back_close() {
        assertEquals(LiveKeyRouter.Action.CLOSE,
                LiveKeyRouter.route(LiveKeyRouter.State.OVERLAY, col("CHANNELS"),
                        KeyEvent.KEYCODE_BACK));
    }

    @Test public void moveColumn_clampsAtEdges() {
        // 不回绕：左缘再左仍 SRC，右缘再右仍 GUIDE
        assertEquals(LiveKeyRouter.Column.SRC,
                LiveKeyRouter.moveColumn(LiveKeyRouter.Column.SRC, false));
        assertEquals(LiveKeyRouter.Column.GUIDE,
                LiveKeyRouter.moveColumn(LiveKeyRouter.Column.GUIDE, true));
        assertEquals(LiveKeyRouter.Column.GROUP,
                LiveKeyRouter.moveColumn(LiveKeyRouter.Column.SRC, true));
        assertEquals(LiveKeyRouter.Column.CHANNELS,
                LiveKeyRouter.moveColumn(LiveKeyRouter.Column.GUIDE, false));
    }
}
