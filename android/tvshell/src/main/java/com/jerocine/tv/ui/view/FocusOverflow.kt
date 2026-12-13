package com.jerocine.tv.ui.view

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView

/**
 * 让聚焦卡片的放大溢出不被外层容器裁掉（2026-12-13 用户要求）。
 *
 * 问题：卡片聚焦时整体放大 1.05，边缘会超出自己的原始边界一小圈。
 * RecyclerView 默认 `clipChildren=true`，父容器（面板 LinearLayout、
 * ScrollView 的 FrameLayout 等）也多是默认裁切 —— 于是放大后的卡片边缘
 * 被「切掉一条」，看起来像卡片缺了一角。
 *
 * 做法：从列表自身往父链上走，把**每一层的 clipChildren 都设为 false**，
 * 直到到达某个「页面级容器」为止。为什么不一路设到根：
 * ViewGroup 关掉裁切会略微增加绘制开销，也没必要越过页面根
 * （页面根外面是 Activity 的 DecorView，那里不需要放开）。
 *
 * 调用点：所有展示 [JcFilmCard] 的 RecyclerView 在 attach 时调用一次
 * （[FilmCardAdapter.onAttachedToRecyclerView] 与 [CategoryAdapter] 里统一调用），
 * 这样分类库 / 分类页 / 演员 / 热榜 / 搜索 / 历史 / 收藏 / 详情相关推荐
 * 全部一次覆盖，不需要每个页面各写一遍。
 */
object FocusOverflow {

    /** 最多向上走几层（防御性上限：真实页面层级远小于这个值） */
    private const val MAX_DEPTH = 8

    fun allowOverflow(list: RecyclerView) {
        list.clipChildren = false
        list.clipToPadding = false
        var parent: android.view.ViewParent? = list.parent
        var depth = 0
        while (parent is ViewGroup && depth < MAX_DEPTH) {
            parent.clipChildren = false
            // 继续往上一层（ViewParent 类型，不是所有 View 都有 parent，直接赋值即可）
            parent = parent.parent
            depth++
        }
    }
}