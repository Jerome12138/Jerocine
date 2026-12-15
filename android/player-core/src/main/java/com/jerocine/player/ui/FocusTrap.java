package com.jerocine.player.ui;

import android.view.View;
import android.view.ViewGroup;

import java.util.ArrayList;
import java.util.List;

/**
 * 覆盖层（设置抽屉等自绘面板）的**焦点陷阱**（2026-12-15）。
 *
 * ## 为什么需要
 *
 * 这类面板是 `root.addView(...)` 挂在 `android.R.id.content` 上的**普通视图**，
 * 不是 Dialog 窗口 —— 它盖住了内容区，但内容区的按钮**依然可聚焦**。
 * D-pad 一按，焦点就穿到遮罩下面去了（用户报「抽屉出现时焦点会切到外面」）。
 *
 * Dialog（`AlertDialog`）不需要它：它是独立 window，焦点天然出不去。
 *
 * ## 做法
 *
 * 只挡 `root` 的**直接子级**（面板之外的那几个内容容器）：ViewGroup 走
 * `FOCUS_BLOCK_DESCENDANTS`（整棵子树不可焦），普通可聚焦 View 走 `setFocusable(false)`。
 * 逐层递归去改各页自己的 focusable 标记会"改花"且还原易漏 —— 挡住直接子级，
 * 等于挡住了它下面的一切，还原也只有这一层。
 *
 * `block()` 幂等（重复调用不重复记录原值），必须成对调用 `release()`。
 */
public final class FocusTrap {

    private final List<View> views = new ArrayList<>();
    /** 0 = ViewGroup（还原 descendantFocusability），1 = 普通 View（还原 isFocusable） */
    private final List<Integer> kinds = new ArrayList<>();
    private final List<Integer> values = new ArrayList<>();

    /**
     * 把 [root] 下除 [keep] 之外的**可见**直接子级挡在焦点之外。
     *
     * @param root 覆盖层所在的容器（通常是 `android.R.id.content`）
     * @param keep 覆盖层自身（要保留可聚焦，绝不能挡）
     */
    public void block(ViewGroup root, View keep) {
        if (root == null) return;
        if (!views.isEmpty()) return; // 幂等：已在拦截中，不重复记录原值
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (child == null || child == keep) continue;
            if (child.getVisibility() != View.VISIBLE) continue;
            if (child instanceof ViewGroup) {
                views.add(child);
                kinds.add(0);
                values.add(((ViewGroup) child).getDescendantFocusability());
                ((ViewGroup) child).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            } else if (child.isFocusable()) {
                views.add(child);
                kinds.add(1);
                values.add(child.isFocusable() ? 1 : 0);
                child.setFocusable(false);
            }
        }
    }

    /** 按原值还原；没拦截过时是空操作。 */
    public void release() {
        for (int i = 0; i < views.size(); i++) {
            View v = views.get(i);
            if (kinds.get(i) == 0) {
                if (v instanceof ViewGroup) {
                    ((ViewGroup) v).setDescendantFocusability(values.get(i));
                }
            } else {
                v.setFocusable(values.get(i) != 0);
            }
        }
        views.clear();
        kinds.clear();
        values.clear();
    }

    /** 当前是否处于拦截态（供测试与断言用） */
    public boolean isBlocking() {
        return !views.isEmpty();
    }
}