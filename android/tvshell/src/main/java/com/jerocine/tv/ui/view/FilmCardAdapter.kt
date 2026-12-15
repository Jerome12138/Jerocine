package com.jerocine.tv.ui.view

import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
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
        gapPx = recyclerView.resources.getDimensionPixelSize(R.dimen.jc_poster_grid_gap)
        // 间距只加在项与项之间（首尾不加），容器 padding 就是唯一的外边距 —— 四边因此对称
        recyclerView.addItemDecoration(CardGapDecoration(gapPx))
        // 放大溢出不被外层裁：列表自身 + 父链每一层都放开 clipChildren
        // （分类库/分类页/演员/热榜/搜索/历史/收藏/详情相关推荐全部经这里，一次覆盖）
        FocusOverflow.allowOverflow(recyclerView)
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
        // 先给列表补上「放大溢出」的横向 padding，再按剩余宽算列宽。
        // 顺序不能反：padding 会吃掉可用宽，先算列宽会把最外列算宽、放大后又溢出到列表外。
        applyOverflowPadding(rv)
        val available = rv.width - rv.paddingLeft - rv.paddingRight
        if (available <= 0) return
        val next = PosterMetrics.columnWidthPx(available, spanCount, gapPx)
        if (next <= 0 || next == columnWidthPx) return
        columnWidthPx = next
        // 已显示的卡片立即套用（首次 recalc 时它们是用旧宽绑定的）
        for (i in 0 until rv.childCount) {
            (rv.getChildAt(i) as? JcFilmCard)?.setColumnWidth(next)
        }
        // recalc 会被 addOnLayoutChangeListener 在**布局过程中**触发；
        // 此时直接 notify* 会抛 "Cannot call this method while RecyclerView is computing a layout"。
        // 宽度值已立即生效，重新绑定推迟到下一帧即可。
        rv.post { if (rv.adapter === this) notifyItemRangeChanged(0, itemCount) }
    }

    /**
     * 让「聚焦放大」整段发生在列表**内部**（2026-12-15，用户报「片库卡片放大后左边被裁」
     * 「热榜左右边缘被切掉」）。
     *
     * 为什么改在列表自己的 padding 上做，而不是继续调祖先的 `clipChildren`：
     * 放大溢出只能落在"某个容器的 padding"里才安全 —— 祖先的 padding 是页面留白，
     * 各页不同（24dp / 12dp / 0），靠一张张页面去对齐必然漏。列表 padding 是**本组件自己的**，
     * 只要它 ≥ 溢出量，无论祖先怎么裁、留白多少，白框都不会被切掉。
     *
     * 代价：列宽会少 2×padding（1920 屏上每张卡少约 7px ≈ 3dp），肉眼不可见；
     * 换来的是"从几何上不可能被裁"，且有 [PosterMetrics.focusOverflowPx] 的单测守着这个不等式。
     */
    private fun applyOverflowPadding(rv: RecyclerView) {
        val raw = rv.width - rv.paddingLeft - rv.paddingRight
        if (raw <= 0) return
        val estimate = PosterMetrics.columnWidthPx(raw, spanCount, gapPx)
        if (estimate <= 0) return
        val pad = PosterMetrics.focusOverflowPx(estimate, CARD_FOCUS_SCALE) + 1
        if (rv.paddingLeft == pad && rv.paddingRight == pad) return
        rv.setPadding(pad, rv.paddingTop, pad, rv.paddingBottom)
    }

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
}