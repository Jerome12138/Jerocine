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

/**
 * 把焦点交给「导航条里**指定位置**的那一项」（2026-12-15 用户第 1 条）。
 *
 * 为什么不能只 `nav.requestFocus()`：RecyclerView 拿到焦点后，框架会把焦点继续交给
 * **第一个可聚焦子项**，与"当前标签"无关 —— 用户看到的就是「按返回后永远聚焦在首页标签」。
 *
 * 这里按选中位置取那一项的视图请求焦点；项还没布局出来（离屏）就先滚过去、
 * 下一帧再请求。返回 true = 焦点已经落在目标项上。
 */
internal fun focusNavItem(nav: androidx.recyclerview.widget.RecyclerView, selectedPosition: Int): Boolean {
    if (selectedPosition < 0) return false
    val lm = nav.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager ?: return false
    val target = lm.findViewByPosition(selectedPosition)
    if (target != null && target.requestFocus()) return true
    nav.scrollToPosition(selectedPosition)
    nav.post {
        (nav.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager)
            ?.findViewByPosition(selectedPosition)
            ?.requestFocus()
    }
    return false
}
