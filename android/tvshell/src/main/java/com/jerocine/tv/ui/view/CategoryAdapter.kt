package com.jerocine.tv.ui.view

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.R
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.vm.CategoryRow

class CategoryAdapter(
    private val onPosterClick: (Long) -> Unit,
    private val onMoreClick: (String) -> Unit,
    /** 栅格列数（分类页 6 列）；用于把卡片宽反算成「可用宽 - 列数×间距」/ 列数 */
    private val spanCount: Int = 6,
) : ListAdapter<CategoryRow, RecyclerView.ViewHolder>(DiffCallback) {
    /** 算好的每列宽（px）；0 = 尚未测量 */
    private var itemWidthPx = 0
    private var gapPx = 0

    init {
        setHasStableIds(true)
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        gapPx = recyclerView.resources.getDimensionPixelSize(R.dimen.jc_poster_grid_gap)
        recyclerView.addItemDecoration(CardGapDecoration(gapPx))
        FocusOverflow.allowOverflow(recyclerView)
        recyclerView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> recalc(recyclerView) }
        recyclerView.post { recalc(recyclerView) }
    }

    private fun recalc(rv: RecyclerView) {
        val w = rv.width - rv.paddingLeft - rv.paddingRight
        if (w <= 0) return
        val next = com.jerocine.shell.vm.PosterMetrics.columnWidthPx(w, spanCount, gapPx)
        if (next <= 0 || next == itemWidthPx) return
        itemWidthPx = next
        // 同上：布局回调里不能直接 notify
        rv.post { if (rv.adapter === this) notifyItemRangeChanged(0, itemCount) }
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is CategoryRow.Header -> TYPE_HEADER
        is CategoryRow.Poster -> TYPE_POSTER
    }

    override fun getItemId(position: Int): Long = when (val row = getItem(position)) {
        is CategoryRow.Header -> Long.MIN_VALUE + row.key.hashCode().toLong()
        is CategoryRow.Poster -> 31L * row.sectionKey.hashCode() + row.card.mid
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderHolder(inflater.inflate(R.layout.item_category_header, parent, false), onMoreClick)
        } else {
            // 卡片组件自带绑定与尺寸，这里只做「容器 + 列宽供给」
            PosterHolder(JcFilmCard.create(parent), onPosterClick)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is CategoryRow.Header -> (holder as HeaderHolder).bind(row)
            is CategoryRow.Poster -> (holder as PosterHolder).bind(row.card, itemWidthPx)
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is PosterHolder) holder.recycle()
    }

    /** 行内影片卡：复用同一个组件，尺寸由本适配器算好的列宽驱动 */
    class PosterHolder(val card: JcFilmCard, onClick: (Long) -> Unit) :
        RecyclerView.ViewHolder(card) {
        init {
            card.onCardClick = onClick
        }

        fun bind(item: com.jerocine.shell.data.Card, columnWidthPx: Int) {
            card.setColumnWidth(columnWidthPx)
            card.bind(item)
        }

        fun recycle() = card.recycle()
    }

    class HeaderHolder(itemView: View, private val onMoreClick: (String) -> Unit) :
        RecyclerView.ViewHolder(itemView) {
        private val title = itemView.findViewById<TextView>(R.id.category_section_title)
        private val subtitle = itemView.findViewById<TextView>(R.id.category_section_subtitle)
        private val more = itemView.findViewById<View>(R.id.category_section_more)
        private var sort = ""

        init {
            more.installTvFocusAnimation()
            more.setOnClickListener { onMoreClick(sort) }
        }

        fun bind(row: CategoryRow.Header) {
            title.text = row.title
            subtitle.text = row.subtitle
            sort = row.sort
            more.visibility = View.VISIBLE
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<CategoryRow>() {
        override fun areItemsTheSame(oldItem: CategoryRow, newItem: CategoryRow): Boolean = when {
            oldItem is CategoryRow.Header && newItem is CategoryRow.Header -> oldItem.key == newItem.key
            oldItem is CategoryRow.Poster && newItem is CategoryRow.Poster ->
                oldItem.sectionKey == newItem.sectionKey && oldItem.card.mid == newItem.card.mid
            else -> false
        }

        override fun areContentsTheSame(oldItem: CategoryRow, newItem: CategoryRow): Boolean = when {
            // Header/Poster 都是 data class：智能转换后 == 为逐字段相等（含 Card.equals）
            oldItem is CategoryRow.Header && newItem is CategoryRow.Header -> oldItem == newItem
            oldItem is CategoryRow.Poster && newItem is CategoryRow.Poster -> oldItem == newItem
            else -> false
        }
    }

    companion object {
        const val TYPE_HEADER = 0
        const val TYPE_POSTER = 1
    }
}
