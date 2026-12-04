package com.jerocine.player;

import static org.junit.Assert.assertEquals;

import android.view.KeyEvent;

import org.junit.Test;

/**
 * LiveKeyRouter 键位路由单测（画面态 / 浮层态 × 三列 × 各键）。
 *
 * <p>2026-12-04 定稿：浮层只有源 / 频道 / 指南三列（分组列删除），
 * 焦点列决定窄条形态，所以「源列再按 ←」「指南列再按 →」都是 NONE。
 */
public class LiveKeyRouterTest {

    private static LiveKeyRouter.Column col(String name) {
        switch (name) {
            case "SRC": return LiveKeyRouter.Column.SRC;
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
        // 画面态 ←→ 与 ↑↓ 一样切台；换源只在浮层源列按 OK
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
        // 源列是最左：再 ← 没有可去之处（不做回绕）
        assertEquals(LiveKeyRouter.Action.NONE,
                LiveKeyRouter.route(LiveKeyRouter.State.OVERLAY, col("SRC"),
                        KeyEvent.KEYCODE_DPAD_LEFT));
        // 指南列是最右：再 → 没有可去之处
        assertEquals(LiveKeyRouter.Action.NONE,
                LiveKeyRouter.route(LiveKeyRouter.State.OVERLAY, col("GUIDE"),
                        KeyEvent.KEYCODE_DPAD_RIGHT));
    }

    @Test public void overlay_srcRight_collapsesBack() {
        // 源列按 → 回频道列（控制器据此把窄条形态切回去）
        assertEquals(LiveKeyRouter.Action.MOVE_COLUMN_RIGHT,
                LiveKeyRouter.route(LiveKeyRouter.State.OVERLAY, col("SRC"),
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
        assertEquals(LiveKeyRouter.Action.OK_ACTIVATE,
                LiveKeyRouter.route(LiveKeyRouter.State.OVERLAY, col("SRC"),
                        KeyEvent.KEYCODE_DPAD_CENTER));
    }

    @Test public void overlay_menu_shortPressCollectsOnlyInChannelColumn() {
        // 短按 MENU 只在频道列切收藏；源/指南列不响应（既不再关浮层，避免误触）
        assertEquals(LiveKeyRouter.Action.COLLECT_TOGGLE,
                LiveKeyRouter.route(LiveKeyRouter.State.OVERLAY, col("CHANNELS"),
                        KeyEvent.KEYCODE_MENU));
        assertEquals(LiveKeyRouter.Action.NONE,
                LiveKeyRouter.route(LiveKeyRouter.State.OVERLAY, col("SRC"),
                        KeyEvent.KEYCODE_MENU));
        assertEquals(LiveKeyRouter.Action.NONE,
                LiveKeyRouter.route(LiveKeyRouter.State.OVERLAY, col("GUIDE"),
                        KeyEvent.KEYCODE_MENU));
    }

    @Test public void overlay_back_close_fromAnyColumn() {
        // BACK 直接关浮层（2026-12-04 用户否掉「先收源列」的两段式）
        for (String c : new String[]{"SRC", "CHANNELS", "GUIDE"}) {
            assertEquals(LiveKeyRouter.Action.CLOSE,
                    LiveKeyRouter.route(LiveKeyRouter.State.OVERLAY, col(c),
                            KeyEvent.KEYCODE_BACK));
        }
    }

    @Test public void moveColumn_clampsAtEdges() {
        // 不回绕：左缘再左仍 SRC，右缘再右仍 GUIDE
        assertEquals(LiveKeyRouter.Column.SRC,
                LiveKeyRouter.moveColumn(LiveKeyRouter.Column.SRC, false));
        assertEquals(LiveKeyRouter.Column.GUIDE,
                LiveKeyRouter.moveColumn(LiveKeyRouter.Column.GUIDE, true));
        // 三列顺序：SRC ↔ CHANNELS ↔ GUIDE
        assertEquals(LiveKeyRouter.Column.CHANNELS,
                LiveKeyRouter.moveColumn(LiveKeyRouter.Column.SRC, true));
        assertEquals(LiveKeyRouter.Column.SRC,
                LiveKeyRouter.moveColumn(LiveKeyRouter.Column.CHANNELS, false));
        assertEquals(LiveKeyRouter.Column.GUIDE,
                LiveKeyRouter.moveColumn(LiveKeyRouter.Column.CHANNELS, true));
        assertEquals(LiveKeyRouter.Column.CHANNELS,
                LiveKeyRouter.moveColumn(LiveKeyRouter.Column.GUIDE, false));
    }

    @Test public void playing_menuAndInfo_openOverlay() {
        // 2026-12-04 用户反馈「直播时按菜单键没反应」：MENU/INFO 在画面态也必须打开浮层。
        assertEquals(LiveKeyRouter.Action.OPEN_OVERLAY,
                LiveKeyRouter.route(LiveKeyRouter.State.PLAYING, col("CHANNELS"),
                        KeyEvent.KEYCODE_MENU));
        assertEquals(LiveKeyRouter.Action.OPEN_OVERLAY,
                LiveKeyRouter.route(LiveKeyRouter.State.PLAYING, col("CHANNELS"),
                        KeyEvent.KEYCODE_INFO));
    }
}
