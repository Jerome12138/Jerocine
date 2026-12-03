package com.jerocine.player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 四列滑动窗口：始终显示 3 列（当前列 + 相邻列，边界处窗口平移补满），其余 1 列隐藏。
 *
 * <p>窗口起点在 [0, 1] 间平移，保证包含当前列且恒为 3 列：
 * <pre>
 *   当前列  显示列
 *   SRC     ①源 + ②分组 + ③频道
 *   GROUP   ①源 + ②分组 + ③频道
 *   CHANNELS ②分组 + ③频道 + ④指南
 *   GUIDE   ②分组 + ③频道 + ④指南
 * </pre>
 *
 * <p>纯函数、无副作用，可单测锁定。
 */
public final class LiveColumns {

    private LiveColumns() {}

    public static List<LiveKeyRouter.Column> visible(LiveKeyRouter.Column cur) {
        LiveKeyRouter.Column[] all = {
            LiveKeyRouter.Column.SRC, LiveKeyRouter.Column.GROUP,
            LiveKeyRouter.Column.CHANNELS, LiveKeyRouter.Column.GUIDE };
        int idx = -1;
        for (int i = 0; i < all.length; i++) {
            if (all[i] == cur) { idx = i; break; }
        }
        if (idx < 0) return Arrays.asList(all);
        // 恒为 3 列：窗口起点在 [0,1] 间平移，保证包含当前列
        int start = Math.min(Math.max(idx - 1, 0), 1);
        List<LiveKeyRouter.Column> out = new ArrayList<>(3);
        for (int i = start; i < start + 3; i++) out.add(all[i]);
        return out;
    }
}
