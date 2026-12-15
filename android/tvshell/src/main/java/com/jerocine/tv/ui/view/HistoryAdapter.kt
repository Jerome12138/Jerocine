package com.jerocine.tv.ui.view

import com.jerocine.shell.motion.FocusMotion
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
import com.jerocine.shell.data.LiveLastViewed
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.vm.HistoryRow
import com.jerocine.shell.vm.historyUpdatedLabel

class HistoryAdapter(
    private val onItemClick: (com.jerocine.shell.data.HistoryItem) -> Unit,
    /** 管理模式点删除按钮（原 item_history 的删除覆盖层，现由 JcFilmCard 组件承担） */
    private val onDeleteClick: (com.jerocine.shell.data.HistoryItem) -> Unit = {},
) : ListAdapter<HistoryRow, RecyclerView.ViewHolder>(DiffCallback) {
    var manageMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            notifyItemRangeChanged(0, itemCount, PAYLOAD_MODE)
        }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        // 聚焦放大不被外层裁切（2026-12-13）
        FocusOverflow.allowOverflow(recyclerView)
    }

    init {
        setHasStableIds(true)
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is HistoryRow.Header -> TYPE_HEADER
        is HistoryRow.Item -> TYPE_ITEM
    }

    override fun getItemId(position: Int): Long = when (val row = getItem(position)) {
        is HistoryRow.Header -> Long.MIN_VALUE + row.bucket.hashCode().toLong()
        is HistoryRow.Item -> 31L * row.bucket.hashCode() + 17L * row.history.mid + row.history.episodeNumber()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderHolder(inflater.inflate(R.layout.item_category_header, parent, false))
        } else {
            ItemHolder(JcFilmCard.create(parent), onItemClick, onDeleteClick)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = bind(holder, position)

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_MODE) && holder is ItemHolder) {
            holder.bindMode(manageMode)
        } else {
            bind(holder, position)
        }
    }

    private fun bind(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is HistoryRow.Header -> (holder as HeaderHolder).bind(row)
            is HistoryRow.Item -> (holder as ItemHolder).bind(row, manageMode)
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is ItemHolder) holder.recycle()
    }

    class HeaderHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val title = itemView.findViewById<TextView>(R.id.category_section_title)
        private val subtitle = itemView.findViewById<TextView>(R.id.category_section_subtitle)

        fun bind(row: HistoryRow.Header) {
            title.text = row.label
            subtitle.text = ""
        }
    }

    class ItemHolder(
        val card: JcFilmCard,
        private val onItemClick: (com.jerocine.shell.data.HistoryItem) -> Unit,
        private val onDelete: (com.jerocine.shell.data.HistoryItem) -> Unit,
    ) : RecyclerView.ViewHolder(card) {
        private var history: com.jerocine.shell.data.HistoryItem? = null

        init {
            card.onCardClick = { history?.let(onItemClick) }
            card.onDeleteClick = { history?.let(onDelete) }
        }

        /**
         * 绑定一条历史。
         *
         * 卡片本体是 [JcFilmCard]（与首页/分类页同一个组件），这里只做三处历史专属覆盖：
         * - 封面底部的集号：用 `episodeLabel()`（web 是「看到 第 N 集」，窄卡上只放集号）
         * - 副信息：用「多久之前」，而不是影片卡的「年份 · 地区」
         * - 进度条：`progressFraction()`，没有进度就不显示
         * 直播条目（mid = LIVE_HISTORY_MID）没有海报，改用本地图标。
         */
        fun bind(row: HistoryRow.Item, manageMode: Boolean) {
            val h = row.history
            history = h
            val isLive = h.mid == LiveLastViewed.LIVE_HISTORY_MID
            val cardData = h.previewCard()
            card.bind(
                cardData,
                progressFraction = if (isLive) 0f else h.progressFraction(),
                // 2026-12-13 用户：历史卡没有「年份·地区」这种描述，把**当前看到第几集**
                // 放在描述位置（原来塞在封面底部的集号条里，和海报水印叠在一起看不清）。
                // 封面底部条留空 → 海报完整露出，信息都在下方白底块里。
                epText = if (isLive) h.remarks.ifBlank { h.cName } else "",
                metaText = if (isLive) {
                    listOf(h.cName, historyUpdatedLabel(h)).filter { it.isNotBlank() }.joinToString(" · ")
                } else {
                    // 只放集号（2026-12-13）：卡宽约 129dp，11sp 下「看到 第 30 集 · 41 分钟前」
                    // 会被省略成「看到 第 30…」—— 用户正是因为这个看不到「第 30 集」。
                    // 时间戳在历史页列表里有，这里不重复。
                    h.episodeLabel()
                },
            )
            if (isLive) card.setCoverResource(R.drawable.ic_live)
            card.setDeleteVisible(manageMode)
        }

        fun bindMode(manageMode: Boolean) = card.setDeleteVisible(manageMode)

        fun recycle() = card.recycle()
    }

    private object DiffCallback : DiffUtil.ItemCallback<HistoryRow>() {
        override fun areItemsTheSame(oldItem: HistoryRow, newItem: HistoryRow): Boolean = when {
            oldItem is HistoryRow.Header && newItem is HistoryRow.Header -> oldItem.bucket == newItem.bucket
            oldItem is HistoryRow.Item && newItem is HistoryRow.Item ->
                oldItem.bucket == newItem.bucket && oldItem.history.mid == newItem.history.mid &&
                    oldItem.history.episodeNumber() == newItem.history.episodeNumber()
            else -> false
        }

        override fun areContentsTheSame(oldItem: HistoryRow, newItem: HistoryRow): Boolean = when {
            // Header/Item 都是 data class：智能转换后 == 为逐字段相等（含 HistoryItem.equals）
            oldItem is HistoryRow.Header && newItem is HistoryRow.Header -> oldItem == newItem
            oldItem is HistoryRow.Item && newItem is HistoryRow.Item -> oldItem == newItem
            else -> false
        }
    }

    companion object {
        const val TYPE_HEADER = 0
        const val TYPE_ITEM = 1
        private const val PAYLOAD_MODE = "manage-mode"
    }
}
