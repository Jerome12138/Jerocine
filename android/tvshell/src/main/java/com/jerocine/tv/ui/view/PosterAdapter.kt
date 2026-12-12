package com.jerocine.tv.ui.view

import com.jerocine.shell.motion.FocusMotion
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.LayoutRes
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.core.view.isVisible
import coil.dispose
import java.util.Locale
import com.jerocine.tv.R
import com.jerocine.shell.data.Card
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.vm.PosterMetrics

class PosterAdapter(
    private val onClick: (Long) -> Unit,
    @LayoutRes private val layoutRes: Int = R.layout.item_poster,
    /**
     * >0：按网格列数自适应每列宽（每列 = (列表可用宽 - 列数×间距) / 列数），
     * 保证列数不溢出（首页面板 3 列 / 演员 4 列 / 热榜 4 列 / 搜索 4 列）。
     * 0：沿用 XML 固定宽（详情相关推荐横向行）。
     */
    private val spanCount: Int = 0,
) : ListAdapter<Card, PosterAdapter.ViewHolder>(DiffCallback) {
    /** 自适应算出的每列像素宽；0 = 尚未测量，沿用 XML */
    private var itemWidthPx = 0
    private var gapPx = 0

    init {
        setHasStableIds(true)
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        if (spanCount <= 0) return
        gapPx = recyclerView.resources.getDimensionPixelSize(R.dimen.jc_poster_card_gap)
        // 列宽只在「列表实测宽」可知时算得准；宽变了（旋屏/换设备）重算一次
        recyclerView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> recalc(recyclerView) }
        recyclerView.post { recalc(recyclerView) }
    }

    private fun recalc(rv: RecyclerView) {
        val w = rv.width - rv.paddingLeft - rv.paddingRight
        if (w <= 0) return
        val next = PosterMetrics.columnWidthPx(w, spanCount, gapPx)
        if (next <= 0 || next == itemWidthPx) return
        itemWidthPx = next
        // 行高跟随列宽：固定 238dp 配 3 列卡片会在色块底部空出 35dp（见 PosterMetricsTest）。
        // 骨架屏与真实内容用同一个数，加载完不会跳一下。
        val fallback = rv.resources.getDimensionPixelSize(R.dimen.jc_poster_row_height)
        val rowH = PosterMetrics.rowHeightPx(next, rv.paddingTop, fallback)
        rv.layoutParams?.let { lp ->
            if (rowH > 0 && lp.height != rowH) {
                lp.height = rowH
                rv.layoutParams = lp
            }
        }
        // 已显示的卡片立即套用（首次 recalc 时 bind 已跑过，用的是旧宽）
        for (i in 0 until rv.childCount) applyItemSizing(rv.getChildAt(i), next)
    }

    override fun getItemId(position: Int): Long = getItem(position).mid

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(layoutRes, parent, false)
        return ViewHolder(view, onClick) { itemWidthPx }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.recycle()
    }

    class ViewHolder(
        itemView: View,
        private val onClick: (Long) -> Unit,
        private val itemWidthPx: () -> Int = { 0 },
    ) : RecyclerView.ViewHolder(itemView) {
        private val cover = itemView.findViewById<ImageView>(R.id.poster_cover)
        private val title = itemView.findViewById<TextView>(R.id.poster_title)
        private val meta = itemView.findViewById<TextView>(R.id.poster_meta)
        // 三处角标（对齐 web FilmCard：左上榜位 / 右上评分 / 底部集数）
        private val hotBadge = itemView.findViewById<TextView>(R.id.poster_hot_badge)
        private val scoreBadge = itemView.findViewById<TextView>(R.id.poster_score_badge)
        private val epInfo = itemView.findViewById<TextView>(R.id.poster_epinfo)
        private var mid: Long = 0

        init {
            itemView.installTvFocusAnimation()
            itemView.setOnClickListener { onClick(mid) }
        }

        fun bind(card: Card) {
            applyItemSizing(itemView, itemWidthPx())
            itemView.resetTvFocusAnimation()
            if (itemView.isFocused) {
                val scale = com.jerocine.player.ui.JcVisual.focusMotionFor(com.jerocine.player.ui.JcVisual.currentMotionMode()).scale
                itemView.scaleX = scale
                itemView.scaleY = scale
                itemView.translationZ = 8f
            }
            mid = card.mid
            itemView.tag = card.mid
            itemView.contentDescription = card.name
            title.text = card.name
            // 副信息：年份 + 地区（web FilmCard 的 sub 走 meta 组合，逐字对齐其字段）
            meta.text = listOfNotNull(
                card.year.takeIf { it > 0 }?.toString(),
                card.area.ifBlank { null },
            ).joinToString(" · ")

            // 右上角评分：web 用 toFixed(1)，且只有 dbScore > 0 才渲染角标
            if (card.dbScore > 0) {
                scoreBadge.text = String.format(Locale.US, "★ %.1f", card.dbScore)
                scoreBadge.isVisible = true
            } else {
                scoreBadge.isVisible = false
            }

            // 左上角热度榜位：web 只有 hotRank > 0 才渲染，文案 No.N
            if (card.hotRank > 0) {
                hotBadge.text = "No.${card.hotRank}"
                hotBadge.isVisible = true
            } else {
                hotBadge.isVisible = false
            }

            // 封面底部集数：web 的 remarks 原样显示（更新至 N 集 / HD / 独播）
            if (card.remarks.isNotBlank()) {
                epInfo.text = card.remarks
                epInfo.isVisible = true
            } else {
                epInfo.isVisible = false
            }

            cover.loadTvPoster(card.cover, card.name)
        }

        fun recycle() {
            itemView.resetTvFocusAnimation()
            cover.dispose()
            cover.setImageDrawable(null)
        }
    }

    companion object {
        /**
         * 按给定列宽调整一张海报卡：卡片宽度 = [widthPx]；封面改为同宽并保持
         * `jc_poster_cover_width : jc_poster_cover_height` 的原比例（不硬编码尺寸，径取 dimen）。
         *
         * 为什么不在 XML 里直接 match_parent：item_poster 是分类库 / 详情 / 搜索共用的，
         * 那些页面要固定宽（4 列 / 6 列），只有首页面板需要 3 等分自适应。
         */
        fun applyItemSizing(itemView: View, widthPx: Int) {
            if (widthPx <= 0) return
            val lp = itemView.layoutParams ?: return
            if (lp.width != widthPx) {
                lp.width = widthPx
                itemView.layoutParams = lp
            }
            // 封面高度不再手算：PosterRatioImageView 自己按 3:4 测量（对齐 web
            // `.jc-tv-card .poster { aspect-ratio: 3/4 }`）。这里只保证它是 match_parent，
            // 宽度由上面的卡片宽决定 —— 一处算宽、一处算比例，不再两个地方各写一遍。
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<Card>() {
        override fun areItemsTheSame(oldItem: Card, newItem: Card) = oldItem.mid == newItem.mid
        override fun areContentsTheSame(oldItem: Card, newItem: Card) = oldItem == newItem
    }
}
