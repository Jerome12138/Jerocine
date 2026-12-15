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
            HeaderHolder(
                inflater.inflate(R.layout.item_category_header, parent, false).apply {
                    // 「更多」聚焦放大时白边被行边界裁掉（用户 2026-12-15）—— 行级放开裁切
                    FocusOverflow.allowOverflowRow(this)
                },
                onMoreClick,
            )
        } else {
            // 卡片组件自带绑定与尺寸，这里只做「容器 + 列宽供给」
            PosterHolder(JcFilmCard.create(parent), onPosterClick)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is CategoryRow.Header -> (holder as HeaderHolder).bind(row, compact = position == 0)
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
        private val regularHeaderHeightPx =
            itemView.resources.getDimensionPixelSize(R.dimen.jc_category_header_h)
        private val compactPadTopPx =
            itemView.resources.getDimensionPixelSize(R.dimen.jc_category_header_compact_pad_top)
        private val compactPadBottomPx =
            itemView.resources.getDimensionPixelSize(R.dimen.jc_category_header_pad_bottom)

        init {
            more.installTvFocusAnimation()
            more.setOnClickListener { onMoreClick(sort) }
        }

        /**
         * @param compact 首行紧凑版（2026-12-14）
         *
         * 分类页作为首页内容区的一个 Tab 时，页面顶部留白由宿主让出（76dp），
         * 而 `item_category_header` 是 **72dp 固定高 + gravity=bottom** —— 标题被压到行底，
         * 于是 76dp 起点到标题之间出现约 26dp 的**纯黑空档**（首页那段立刻有面板底色，
         * 所以没有这个观感）。实测：首页内容起点 152px、分类 Tab 首行标题 205px。
         *
         * 首行没有「上一组内容」，不需要这段间距 → 用紧凑高度 + 垂直居中；
         * **后续分组保持 72dp + 底部对齐**，分类页内部的组间距观感不变。
         */
        fun bind(row: CategoryRow.Header, compact: Boolean = false) {
            title.text = row.title
            subtitle.text = row.subtitle
            sort = row.sort
            more.visibility = View.VISIBLE
            // 首行「紧凑」只压缩**外部留白**，绝不动内部元素高度。
            // 上一版把整行压到 40dp，而右侧「更多」按钮本身 38dp、又底部对齐 + paddingBottom 12dp，
            // 可用空间只剩 28dp → 按钮上下被裁（用户实测发现）。
            // 现在首行改 wrap_content + 小内距：高度由 38dp 按钮 + 上下内距自然撑出，
            // 常规行仍回到 72dp 固定 + 底部对齐（分类页内部的组间距观感不变）。
            itemView.layoutParams = itemView.layoutParams.apply {
                height = if (compact) {
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                } else {
                    regularHeaderHeightPx
                }
            }
            (itemView as android.widget.LinearLayout).apply {
                gravity = if (compact) {
                    android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
                } else {
                    android.view.Gravity.BOTTOM or android.view.Gravity.START
                }
                setPadding(
                    paddingLeft,
                    if (compact) compactPadTopPx else 0,
                    paddingRight,
                    compactPadBottomPx,
                )
            }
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
