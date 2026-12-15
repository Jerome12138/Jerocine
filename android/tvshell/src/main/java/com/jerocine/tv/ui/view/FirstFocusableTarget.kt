package com.jerocine.tv.ui.view

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView

/**
 * 按**视觉顺序**取容器里第一个可聚焦元素（2026-12-14）。
 *
 * 用途：首页冷启动时的初始焦点。
 *
 * 之前写死 `if (hero.isVisible) hero.requestFocus() else ...`，于是冷启动焦点总是落在
 * 右上角的 hero 上 —— 而视觉上的「开头」是左上第一张近期历史卡。用户按 →/↓ 时
 * 会从画面右上开始走，违背阅读顺序（用户报「首页聚焦为什么不在最开头」）。
 *
 * 为什么不靠系统默认焦点算法：它会自己挑一个「最近」的元素（常常是顶栏胶囊或
 * 第一个可聚焦容器），同样不是阅读顺序。
 *
 * 遍历规则（深度优先、按添加顺序 = 布局顺序）：
 * - 不可见分支整枝跳过；
 * - ViewGroup 先找子级（卡片里的 ImageView 不可聚焦 → 落到卡片自身）；
 * **RecyclerView 特殊处理**：它的「视觉第一个元素」是第 0 个 child，不是它自己。
 *   没 layout 完（childCount == 0）时返回 null，由调用方 post 重试一次 ——
 *   否则会把焦点给到 RecyclerView 容器本身，用户看着「哪都没选中」。
 */
object FirstFocusableTarget {

    fun find(root: View?): View? {
        if (root == null || root.visibility != View.VISIBLE) return null
        // RecyclerView：取第一个可见 child（视觉顺序 = 列表顺序）
        if (root is RecyclerView) {
            for (i in 0 until root.childCount) {
                val child = root.getChildAt(i) ?: continue
                find(child)?.let { return it }
            }
            // 还没绑定任何 item：不要返回容器自身
            return null
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                find(root.getChildAt(i))?.let { return it }
            }
        }
        // 只看 isFocusable：**可见性已由递归入口检查**（不可见的 ViewGroup 根本不会递归进来），
        // 所以这里再问 isShown 是多余的 —— 而且 isShown 要求 View 已 attach 到 window，
        // 单测里构造的 View 永远返回 false，会把正确实现测成失败。
        return if (root.isFocusable) root else null
    }
}