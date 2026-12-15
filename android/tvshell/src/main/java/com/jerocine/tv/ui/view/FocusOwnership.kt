package com.jerocine.tv.ui.view

import android.view.View
import android.view.ViewGroup

/**
 * 「焦点是否落在某个容器（导航条）里」的唯一判定（2026-12-15）。
 *
 * ## 为什么要单独抽出来
 *
 * 返回阶梯的第一级是「焦点不在导航栏 → 先把焦点交回导航栏」。这一级如果判错，
 * 后果不是"多按一下"，而是**把返回键彻底吞掉**：判定说"还在外面" → 每次返回都
 * 重新交一次焦点 → 永远走不到退出闸门（真机上实测过）。
 *
 * ## 坑在哪
 *
 * `ViewGroup.findFocus()` **只返回子项里的焦点**：容器自己持有焦点时它返回 null。
 * 而 `RecyclerView.requestFocus()` 在某些布局时机下会让**容器自身**拿到焦点，
 * 于是"刚交回导航栏"被误判成"焦点还在外面"。
 *
 * 所以必须 `hasFocus() || findFocus() != null` 两件一起看。
 * 这里只做判定，不做移动；移动在 `HomeFragment.focusNav()`。
 */
internal fun holdsFocus(container: View?): Boolean {
    if (container == null) return false
    if (container.hasFocus()) return true
    return container.findFocus() != null
}

/** 便捷重载：传入任意 ViewGroup（导航条 / 抽屉 / 弹窗内容区） */
internal fun ViewGroup.holdsFocus(): Boolean = holdsFocus(this as View)
