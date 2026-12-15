package com.jerocine.tv.ui.view

import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.shell.data.HistoryItem
import com.jerocine.shell.vm.PosterMetrics
import com.jerocine.shell.vm.historyUpdatedLabel
import com.jerocine.tv.R

/**
 * 首页「近期历史」横向行（2026-12-12 改为复用 [JcFilmCard]）。
 *
 * 为什么换：此前它自己有一套 `item_home_recent.xml` —— 又一份封面+标题+副标题的手写结构，
 * 与下方影片卡是**两个组件**。结果就是用户看到的「第一行卡片没显示全、和下面不一样」：
 * 内距、字号、封面比例、圆角都要各维护一遍，必然漂移。
 *
 * 现在只有一处卡片实现：历史卡 = [JcFilmCard] + 进度条 + 两个文案覆盖
 * （「看到 第 N 集」「多久之前」）。列宽仍按面板实测宽反算（3 列），与下方影片面板同源。
 */
class HomeRecentAdapter(
    private val onClick: (Long) -> Unit,
    /** 面板内并列几张卡；与 web `.jc-tv-p3` 同为 3 */
    private val spanCount: Int = 3,
) : ListAdapter<HistoryItem, HomeRecentAdapter.ViewHolder>(DiffCallback) {

    private var columnWidthPx = 0
    private var gapPx = 0

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        gapPx = recyclerView.resources.getDimensionPixelSize(R.dimen.jc_poster_grid_gap)
        recyclerView.addItemDecoration(CardGapDecoration(gapPx, CardGapDecoration.Orientation.HORIZONTAL))
        FocusOverflow.allowOverflow(recyclerView)
        recyclerView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> recalc(recyclerView) }
        recyclerView.post { recalc(recyclerView) }
    }

    private fun recalc(rv: RecyclerView) {
        val available = rv.width - rv.paddingLeft - rv.paddingRight
        if (available <= 0) return
        val next = PosterMetrics.columnWidthPx(available, spanCount, gapPx)
        if (next <= 0 || next == columnWidthPx) return
        columnWidthPx = next
        for (i in 0 until rv.childCount) {
            (rv.getChildAt(i) as? ViewHolder)?.applyWidth(next)
        }
        // 列表高度必须 ≥ 卡片整高，否则卡片会被这条横排**裁掉一截**（真机上表现为
        // 「卡片顶部/底部看不全」）。原来用固定 176dp，而 960dp 视口下 3 列卡片整高约 225dp，
        // 直接裁掉约 49dp。这里按同一套 PosterMetrics 算出来写回，与卡片完全同源。
        val cardH = PosterMetrics.cardHeightPx(next)
        // **底部再留一份 gap**（2026-12-13 用户：历史卡底部间距明显比其它卡片小）。
        // 原来 wantH = cardH + paddingTop：卡片片名行紧贴列表底，下面只剩面板 padding 12dp；
        // 而纵向列表里卡片之间还有 8dp gap，两处视觉密度不一致。
        // 这里补一份 gapPx，让「卡片→容器底」与「卡片→卡片」同值。
        val wantH = cardH + rv.paddingTop + rv.paddingBottom + gapPx
        if (wantH > 0 && rv.layoutParams?.height != wantH) {
            rv.layoutParams = rv.layoutParams?.apply { height = wantH }
        }
        // 布局回调里不能直接 notify（RecyclerView 正在布局会抛异常）
        rv.post { if (rv.adapter === this) notifyItemRangeChanged(0, itemCount) }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(JcFilmCard.create(parent), onClick)

    override fun onBindViewHolder(holder: ViewHolder, position: Int) =
        holder.bind(getItem(position), columnWidthPx)

    override fun onViewRecycled(holder: ViewHolder) = holder.recycle()

    class ViewHolder(private val card: JcFilmCard, onClick: (Long) -> Unit) :
        RecyclerView.ViewHolder(card) {
        private var mid = 0L

        init {
            card.onCardClick = { onClick(it) }
        }

        fun applyWidth(widthPx: Int) = card.setColumnWidth(widthPx)

        fun bind(item: HistoryItem, columnWidthPx: Int = 0) {
            if (columnWidthPx > 0) card.setColumnWidth(columnWidthPx)
            mid = item.mid
            val preview = item.previewCard()
            card.bind(
                preview,
                progressFraction = item.progressFraction(),
                // 集号放封面底部（与 web `.epinfo` 同位）。
                // 副信息**不显示**：web TV 的历史卡只有「海报 + 片名」，
                // 多一行「多久之前」会凭空多出 18dp 底距（用户：历史卡片内部底间距太高）。
                // 只放集号：真机 3 列卡宽约 102dp，加「看到」前缀会被省略成「看到 第 30…」
                // 两处都要有东西（2026-12-13 用户：未放大时底部集号不能空着）：
                // - 封面底部 epText：**未聚焦**时也能看到「第 30 集」（有 56dp 压暗层压住海报水印）
                // - 白底块描述位：**聚焦**时显示「第 30 集 · 41 分钟前」，一次给全
                epText = item.episodeLabel(),
                metaText = listOf(item.episodeLabel(), historyUpdatedLabel(item))
                    .filter { it.isNotBlank() }
                    .joinToString(" · "),
            )
        }

        fun recycle() = card.recycle()
    }

    private object DiffCallback : DiffUtil.ItemCallback<HistoryItem>() {
        override fun areItemsTheSame(oldItem: HistoryItem, newItem: HistoryItem) = oldItem.mid == newItem.mid
        override fun areContentsTheSame(oldItem: HistoryItem, newItem: HistoryItem) = oldItem == newItem
    }
}