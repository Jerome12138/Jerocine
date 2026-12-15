package com.jerocine.tv.ui.view

import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.RecyclerView

/**
 * 顶栏导航胶囊的项间间隙（2026-12-15 用户：「胶囊之间要留 2px 间距，不要挨着了」）。
 *
 * 为什么用装饰器而不是给 item 加 margin：
 * item 自带 margin 时**末项右侧也会留一份**，胶囊条的总宽比内容宽，靠 layout_gravity=center
 * 居中后就整体偏左半个 gap；装饰器的口径是"只加在项与项之间"，末项不加。
 */
class NavGapDecoration(private val gapPx: Int) : RecyclerView.ItemDecoration() {

    override fun getItemOffsets(
        outRect: Rect,
        view: View,
        parent: RecyclerView,
        state: RecyclerView.State,
    ) {
        val position = parent.getChildAdapterPosition(view)
        if (position == RecyclerView.NO_POSITION) return
        // 只在非末项右侧加；末项右侧不加，胶囊条右缘就是最后一项的右缘
        outRect.right = if (position == state.itemCount - 1) 0 else gapPx
    }
}
