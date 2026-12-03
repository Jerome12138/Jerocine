package com.jerocine.player;

import android.view.KeyEvent;

/**
 * 直播页键位路由（纯函数，2026-12-03 电视习惯定稿）。
 *
 * <p>输入：状态（画面态 / 浮层态）+ 当前列 + 键码 → 动作。Activity 只负责把动作翻译成
 * 播放器/视图操作，键位决策本身无副作用、可单测锁定。
 *
 * <ul>
 *   <li>画面态（PLAYING）：↑↓/频道键 切台；←→ 双击换源（单击只提示，由 Activity 用
 *       {@link LiveKeyPolicy} 判定）；OK 开浮层；媒体键切播/暂；BACK 退出。</li>
 *   <li>浮层态（OVERLAY）：←→ 在四列间横移（不换源）；↑↓ 不切台、交 RecyclerView 焦点导航
 *       （路由返回 NONE）；OK 执行当前列动作；MENU/INFO 在频道列切换收藏、其余列关闭浮层；
 *       BACK 关闭浮层。</li>
 * </ul>
 *
 * <p>数字键本次迭代明确不做，落入 default 不接管。
 */
public final class LiveKeyRouter {

    public enum State { PLAYING, OVERLAY }

    /** 四列，从左到右。 */
    public enum Column { SRC, GROUP, CHANNELS, GUIDE }

    public enum Action {
        NONE, ZAP_PREV, ZAP_NEXT, SOURCE_PREV, SOURCE_NEXT,
        OPEN_OVERLAY, CLOSE, MOVE_COLUMN_LEFT, MOVE_COLUMN_RIGHT,
        OK_ACTIVATE, COLLECT_TOGGLE, PLAY_PAUSE, EXIT
    }

    private LiveKeyRouter() {}

    public static Action route(State state, Column column, int keyCode) {
        if (state == State.OVERLAY) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT:  return Action.MOVE_COLUMN_LEFT;
                case KeyEvent.KEYCODE_DPAD_RIGHT: return Action.MOVE_COLUMN_RIGHT;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:       return Action.OK_ACTIVATE;
                case KeyEvent.KEYCODE_MENU:
                case KeyEvent.KEYCODE_INFO:
                    // 仅频道列切换收藏，其余列关闭浮层
                    return column == Column.CHANNELS ? Action.COLLECT_TOGGLE : Action.CLOSE;
                case KeyEvent.KEYCODE_BACK:        return Action.CLOSE;
                default: return Action.NONE;      // ↑↓ 等交给 RecyclerView 焦点导航
            }
        }
        // PLAYING
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: return Action.ZAP_PREV;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_MEDIA_NEXT:    return Action.ZAP_NEXT;
            case KeyEvent.KEYCODE_DPAD_LEFT:      return Action.SOURCE_PREV;
            case KeyEvent.KEYCODE_DPAD_RIGHT:     return Action.SOURCE_NEXT;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_SPACE:          return Action.OPEN_OVERLAY;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: return Action.PLAY_PAUSE;
            case KeyEvent.KEYCODE_BACK:           return Action.EXIT;
            default: return Action.NONE;
        }
    }

    /**
     * 当前列横移后的下一列（不回绕，到头停住）。
     *
     * <p>2026-12-03 定稿：左缘再 ← 停在 SRC、右缘再 → 停在 GUIDE，不做环形回绕。
     */
    public static Column moveColumn(Column cur, boolean right) {
        Column[] order = {Column.SRC, Column.GROUP, Column.CHANNELS, Column.GUIDE};
        int idx = -1;
        for (int i = 0; i < order.length; i++) {
            if (order[i] == cur) { idx = i; break; }
        }
        if (idx < 0) return cur;
        int next = right ? idx + 1 : idx - 1;
        if (next < 0) return cur;
        if (next >= order.length) return cur;
        return order[next];
    }
}
