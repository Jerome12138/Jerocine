package com.jerocine.tv.ui.view

import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.shell.data.Card
import com.jerocine.shell.vm.PosterMetrics
import com.jerocine.tv.R

/**
 * 影片卡列表适配器（2026-12-12，取代 PosterAdapter）。
 *
 * 只有一个职责：把 [Card] 列表塞进 [JcFilmCard]。卡片的绑定与尺寸推导都在组件里，
 * 所以这里**不再有** findViewById、不再有 `applyItemSizing` 静态拷贝。
 *
 * 列宽两种来源：
 * - [spanCount] > 0：按 RecyclerView 实测宽反算「(可用宽 − 列数×间距) / 列数」，
 *   首页面板 3 列、分类库/演员/热榜/搜索 4 列、分类页 6 列；
 * - [spanCount] == 0：沿用 dimen 固定宽（详情页相关推荐的横向行）。
 */
class FilmCardAdapter(
    private val onClick: (Long) -> Unit,
    private val spanCount: Int = 0,
) : ListAdapter<Card, FilmCardAdapter.ViewHolder>(DiffCallback) {

    private var columnWidthPx = 0
    private var gapPx = 0

    override fun getItemId(position: Int): Long = getItem(position).mid

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(JcFilmCard.create(parent), onClick)

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position), columnWidthPx)
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        gapPx = recyclerView.resources.getDimensionPixelSize(R.dimen.jc_poster_card_gap)
        // 列宽只在列表实测宽可知时算得准；宽度变化（旋屏 / 换档 / 分栏后）重算
        recyclerView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> recalc(recyclerView) }
        recyclerView.post { recalc(recyclerView) }
    }

    /**
     * 重算列宽。同时把「卡片整高」交给组件（组件内部据此设封面 3:4），
     * 因此占位卡、骨架、真实卡片三者的高度天然一致，不会出现加载完跳一下。
     */
    private fun recalc(rv: RecyclerView) {
        if (spanCount <= 0) return
        val available = rv.width - rv.paddingLeft - rv.paddingRight
        if (available <= 0) return
        val next = PosterMetrics.columnWidthPx(available, spanCount, gapPx)
        if (next <= 0 || next == columnWidthPx) return
        columnWidthPx = next
        // 已显示的卡片立即套用（首次 recalc 时它们是用旧宽绑定的）
        for (i in 0 until rv.childCount) {
            (rv.getChildAt(i) as? JcFilmCard)?.setColumnWidth(next)
        }
        notifyItemRangeChanged(0, itemCount)
    }

    /** 供外部（如 CategoryAdapter 的行内卡片）取当前列宽 */
    fun currentColumnWidthPx(): Int = columnWidthPx

    class ViewHolder(
        val card: JcFilmCard,
        onClick: (Long) -> Unit,
    ) : RecyclerView.ViewHolder(card) {
        init {
            card.onCardClick = onClick
        }

        fun bind(item: Card, columnWidthPx: Int) {
            card.setColumnWidth(columnWidthPx)
            card.bind(item)
        }

        fun recycle() = card.recycle()
    }

    private object DiffCallback : DiffUtil.ItemCallback<Card>() {
        override fun areItemsTheSame(oldItem: Card, newItem: Card) = oldItem.mid == newItem.mid
        override fun areContentsTheSame(oldItem: Card, newItem: Card) = oldItem == newItem
    }

    companion object {
        /** 供宿主拿 GridLayoutManager 的列数（避免各处再写一遍魔法数字） */
        fun spansOf(rv: RecyclerView): Int =
            (rv.layoutManager as? GridLayoutManager)?.spanCount ?: 0
    }
}