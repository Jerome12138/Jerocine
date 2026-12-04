package com.jerocine.player;

import android.view.KeyEvent;

/**
 * 直播页键位路由（纯函数，2026-12-04 三列定稿）。
 *
 * <p>输入：状态（画面态 / 浮层态）+ 当前焦点列 + 键码 → 动作。Activity 只负责把动作翻译成
 * 播放器/视图操作，键位决策本身无副作用、可单测锁定。
 *
 * <p>浮层只有三列：源 / 频道 / 指南（2026-12-04 用户拍板删掉分组列、直接显示全部频道）。
 * 焦点列同时决定列宽形态：焦点在源列时源列展开、频道与指南一起收窄；其余情况源列是窄条。
 *
 * <ul>
 *   <li>画面态（PLAYING）：↑↓←→/频道键 均为切台；OK 开浮层；媒体键切播/暂；BACK 退出。</li>
 *   <li>浮层态（OVERLAY）：←→ 横移焦点列（源 ↔ 频道 ↔ 指南，不回绕）；↑↓ 不切台、
 *       交 RecyclerView 焦点导航（路由返回 NONE）；OK 执行当前列动作；MENU 短按切收藏、
 *       长按只看收藏（长按由宿主按按压时长判定，路由只给短按动作）；BACK 关闭浮层。</li>
 * </ul>
 *
 * <p>数字键本次迭代明确不做，落入 default 不接管。
 */
public final class LiveKeyRouter {

    public enum State { PLAYING, OVERLAY }

    /** 三列，从左到右。 */
    public enum Column { SRC, CHANNELS, GUIDE }

    public enum Action {
        NONE, ZAP_PREV, ZAP_NEXT,
        OPEN_OVERLAY, CLOSE, MOVE_COLUMN_LEFT, MOVE_COLUMN_RIGHT,
        OK_ACTIVATE, COLLECT_TOGGLE, PLAY_PAUSE, EXIT
    }

    private LiveKeyRouter() {}

    public static Action route(State state, Column column, int keyCode) {
        if (state == State.OVERLAY) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    // 已在最左的源列：没有更左的列可去（源列展开态下 ← 无动作）
                    return column == Column.SRC ? Action.NONE : Action.MOVE_COLUMN_LEFT;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    // 已在最右的指南列：没有更右的列可去
                    return column == Column.GUIDE ? Action.NONE : Action.MOVE_COLUMN_RIGHT;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:       return Action.OK_ACTIVATE;
                case KeyEvent.KEYCODE_MENU:
                case KeyEvent.KEYCODE_INFO:
                    // 短按切当前频道的收藏；长按「只看收藏」由宿主按按压时长另行判定
                    return column == Column.CHANNELS ? Action.COLLECT_TOGGLE : Action.NONE;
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
            case KeyEvent.KEYCODE_DPAD_LEFT:      return Action.ZAP_PREV;
            case KeyEvent.KEYCODE_DPAD_RIGHT:     return Action.ZAP_NEXT;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_SPACE:          return Action.OPEN_OVERLAY;
            // MENU/INFO 在画面态也打开浮层（2026-12-04 用户反馈「按菜单键没反应」）：
            // 遥控器上 MENU 是仅次于 OK 的「想操作一下」直觉键位，此前只有 OK 生效。
            // 浮层态下 MENU 另有含义（短按收藏 / 长按只看收藏），由宿主自己按按压时长判定。
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_INFO:           return Action.OPEN_OVERLAY;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: return Action.PLAY_PAUSE;
            case KeyEvent.KEYCODE_BACK:           return Action.EXIT;
            default: return Action.NONE;
        }
    }

    /**
     * 当前列横移后的下一列（不回绕，到头停住）。
     *
     * <p>左缘 SRC 再 ← 停在 SRC、右缘 GUIDE 再 → 停在 GUIDE，不做环形回绕。
     */
    public static Column moveColumn(Column cur, boolean right) {
        Column[] order = {Column.SRC, Column.CHANNELS, Column.GUIDE};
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
