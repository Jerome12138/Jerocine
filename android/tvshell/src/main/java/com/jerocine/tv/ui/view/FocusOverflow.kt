package com.jerocine.tv.ui.view

import android.view.View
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
    // 2026-12-13 加强：用户报「各个页面边缘依旧被裁」，说明 8 层不够走到
    // 真正会裁切的那一层（Fragment 根 → ScrollView → FrameLayout → DecorView …）。
    // 提高到 32 层，并对每层同时放开 clipToPadding（ScrollView / RecyclerView
    // 的 padding 区默认会被裁，放大项贴边时正好落在那里）。
    private const val MAX_DEPTH = 32

    fun allowOverflow(list: RecyclerView) {
        // **只放开列表自身**（2026-12-14 修「演员页下滑时影片盖住返回按钮/标题」）。
        //
        // 之前把父链每一层 clipChildren 都设为 false，本意是让放大项不被裁，
        // 但代价是列表会把内容**画到兄弟节点之上** —— 演员页的「返回按钮 + 标题」排在
        // 列表之前绘制，列表一放开就越界盖住它们（用户实测下滑时出现）。
        //
        // 现在：父级保持裁剪（兄弟节点安全），列表内部放开（放大项在列表边界内可溢出），
        // 边界的容纳交给**各页面自己的 padding**（放大 1.05 时单边溢出约 4~5dp，留 8dp 足够）。
        list.clipChildren = false
        list.clipToPadding = false
    }
}