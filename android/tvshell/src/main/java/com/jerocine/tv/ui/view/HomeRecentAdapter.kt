package com.jerocine.tv.ui.view

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import com.jerocine.tv.R
import com.jerocine.shell.data.HistoryItem
import com.jerocine.shell.data.ServiceLocator

/**
 * 首页「近期历史」横向行。
 *
 * 列宽与影片卡同口径：按列表实测宽反算「(可用宽 − 列数×间距) / 列数」。
 * 原实现用固定 130dp 卡宽，而面板内宽在真机 853dp 视口下只有约 342dp ——
 * 3 张卡（130×3 + 间距）放不下，第 3 张被面板右缘裁掉（真机截图可见）。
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
        gapPx = recyclerView.resources.getDimensionPixelSize(R.dimen.jc_poster_card_gap)
        recyclerView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> recalc(recyclerView) }
        recyclerView.post { recalc(recyclerView) }
    }

    private fun recalc(rv: RecyclerView) {
        val available = rv.width - rv.paddingLeft - rv.paddingRight
        if (available <= 0) return
        val next = com.jerocine.shell.vm.PosterMetrics.columnWidthPx(available, spanCount, gapPx)
        if (next <= 0 || next == columnWidthPx) return
        columnWidthPx = next
        for (i in 0 until rv.childCount) {
            rv.getChildAt(i).layoutParams?.let { lp ->
                if (lp.width != next) {
                    lp.width = next
                    rv.getChildAt(i).layoutParams = lp
                }
            }
        }
        // 布局回调里不能直接 notify（RecyclerView 正在布局会抛异常）
        rv.post { if (rv.adapter === this) notifyItemRangeChanged(0, itemCount) }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_home_recent, parent, false)
        return ViewHolder(view, onClick)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) =
        holder.bind(getItem(position), columnWidthPx)

    override fun onViewRecycled(holder: ViewHolder) = holder.recycle()

    class ViewHolder(itemView: View, private val onClick: (Long) -> Unit) :
        RecyclerView.ViewHolder(itemView) {
        private val cover = itemView.findViewById<ImageView>(R.id.home_recent_cover)
        private val title = itemView.findViewById<TextView>(R.id.home_recent_title)
        private val episode = itemView.findViewById<TextView>(R.id.home_recent_episode)
        private val progress = itemView.findViewById<ProgressBar>(R.id.home_recent_progress)
        private var mid = 0L

        init {
            itemView.installTvFocusAnimation()
            itemView.setOnClickListener { onClick(mid) }
        }

        fun bind(item: HistoryItem, columnWidthPx: Int = 0) {
            if (columnWidthPx > 0) {
                itemView.layoutParams?.let { lp ->
                    if (lp.width != columnWidthPx) {
                        lp.width = columnWidthPx
                        itemView.layoutParams = lp
                    }
                }
            }
            mid = item.mid
            itemView.tag = mid
            val card = item.previewCard()
            cover.loadTvPoster(card.cover, card.name)
            title.text = card.name
            episode.text = "看到 ${item.episodeLabel()}"
            progress.progress = (item.progressFraction() * 1000).toInt()
            progress.isVisible = item.progressFraction() > 0f
        }

        fun recycle() {
            itemView.resetTvFocusAnimation()
            cover.dispose()
            cover.setImageDrawable(null)
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<HistoryItem>() {
        override fun areItemsTheSame(oldItem: HistoryItem, newItem: HistoryItem) = oldItem.mid == newItem.mid
        override fun areContentsTheSame(oldItem: HistoryItem, newItem: HistoryItem) = oldItem == newItem
    }
}
