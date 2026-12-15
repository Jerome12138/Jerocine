package com.jerocine.tv.ui.view

import android.view.View
import androidx.recyclerview.widget.RecyclerView

/**
 * 从「当前焦点 View」反查它所属列表项的位置与偏移（2026-12-14）。
 *
 * 为什么必须单独成一层：焦点**经常落在列表项的内部**，而不是列表项本身 ——
 * hero 的 ImageView、金刚区卡片、条目里的操作按钮都带 `tag = mid`，
 * 而 `LinearLayoutManager.getPosition(view)`（以及 `getChildAdapterPosition`）
 * 要求传入的是 RecyclerView 的**直接子 View**；传内部 View 时它会把
 * `LinearLayout.LayoutParams` 强转成 `RecyclerView.LayoutParams`，
 * 抛 `ClassCastException` 直接把首页打崩 —— 这就是「新装的应用一进去就闪退」的根因。
 *
 * 所以固定两步：先 `findContainingItemView` 找到所在列表项，再取位置。
 * 任一步失败返回 null（调用方跳过记录），**绝不抛异常**：
 * 这是「尽力记住用户在哪儿」，不该因为一个取不到的位置让 app 崩掉。
 */
internal object ListFocusAnchor {

    /**
     * @param rv 目标列表
     * @param focus 当前焦点 View（可为 null；可以是列表项的任意层级子 View）
     * @return `(adapterPosition, topOffsetPx)`；无法定位返回 null
     */
    fun locate(rv: RecyclerView, focus: View?): Pair<Int, Int>? {
        if (focus == null) return null
        val itemView = rv.findContainingItemView(focus) ?: return null
        val pos = rv.getChildAdapterPosition(itemView)
        if (pos == RecyclerView.NO_POSITION) return null
        return pos to (itemView.top - rv.paddingTop)
    }
}