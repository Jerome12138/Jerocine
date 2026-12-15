package com.jerocine.tv.ui.view

import com.jerocine.shell.vm.HomeSectionItem
import com.jerocine.shell.vm.HomeSectionPair
import com.jerocine.shell.vm.HomePanelTone

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.R
import com.jerocine.shell.data.ServiceLocator

class HomeSectionAdapter(
    private val onPosterClick: (Long) -> Unit,
    private val onCategoryClick: (Long) -> Unit,
    /** 热门榜单面板「更多」→ 热榜页（M6 Task 35） */
    private val onHotBoardMore: () -> Unit = {},
) : ListAdapter<HomeSectionPair, HomeSectionAdapter.ViewHolder>(DiffCallback) {
    private val recycledViewPool = RecyclerView.RecycledViewPool()

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = getItem(position).let { pair ->
        31L * pair.left.stableKey.hashCode() + (pair.right?.stableKey?.hashCode() ?: 0)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_home_section, parent, false)
        return ViewHolder(view as ViewGroup, recycledViewPool, onPosterClick, onCategoryClick, onHotBoardMore)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(getItem(position))

    /**
     * 按 mid 反查所在行并聚焦那张卡（用于从二级页返回时恢复焦点）。
     *
     * @param offset 该行相对列表顶部的偏移（负数 = 已滚过一段）。传 [Int.MIN_VALUE] 时
     *               退回 `scrollToPosition`（对齐到顶），供不需要保位置的调用方使用。
     */
    /**
     * 把焦点放回「某一张海报」。
     *
     * @param preferredRow 离开时焦点的**行下标**（含 header 偏移前的 adapter 位置）。
     *        2026-12-15 用户第 5 条修的就是这里：原来只按 mid 找行，
     *        而**同一部片会同时出现在「热门榜单」和别的分类行**里，
     *        `indexOfFirst` 命中的可能是别行的那一份 —— 用户看到「焦点跳到下面别的分类的同一影片」。
     *        现在先在离开时那一行里找，找不到才退回全局按 mid 搜。
     */
    fun requestPosterFocus(
        outer: RecyclerView,
        mid: Long,
        adapterOffset: Int,
        offset: Int = Int.MIN_VALUE,
        preferredRow: Int? = null,
    ): Boolean {
        fun pairHasMid(index: Int): Boolean {
            val pair = currentList.getOrNull(index) ?: return false
            return pair.left.items.any { it.mid == mid } || pair.right?.items?.any { it.mid == mid } == true
        }
        val preferredIndex = preferredRow?.minus(adapterOffset)
        val pairIndex = when {
            // ① 优先：离开时那一行里就有这张卡
            preferredIndex != null && preferredIndex >= 0 && pairHasMid(preferredIndex) -> preferredIndex
            // ② 兜底：该卡换行/顺序变了 → 全局按 mid 找
            else -> currentList.indices.firstOrNull { pairHasMid(it) } ?: -1
        }
        if (pairIndex < 0) return false
        val outerPosition = pairIndex + adapterOffset
        val lm = outer.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
        if (offset != Int.MIN_VALUE && lm != null) {
            lm.scrollToPositionWithOffset(outerPosition, offset)
        } else {
            outer.scrollToPosition(outerPosition)
        }
        outer.post {
            (outer.findViewHolderForAdapterPosition(outerPosition) as? ViewHolder)
                ?.requestPosterFocus(mid)
        }
        return true
    }

    class ViewHolder(
        root: ViewGroup,
        pool: RecyclerView.RecycledViewPool,
        onPosterClick: (Long) -> Unit,
        onCategoryClick: (Long) -> Unit,
        onHotBoardMore: () -> Unit,
    ) : RecyclerView.ViewHolder(root) {
        private val left = PanelBinding(root, "left", pool, onPosterClick, onCategoryClick, onHotBoardMore)
        private val right = PanelBinding(root, "right", pool, onPosterClick, onCategoryClick, onHotBoardMore)

        fun bind(pair: HomeSectionPair) {
            left.bind(pair.left)
            right.root.isVisible = pair.right != null
            pair.right?.let(right::bind)
        }

        fun requestPosterFocus(mid: Long) {
            if (left.requestPosterFocus(mid)) return
            right.requestPosterFocus(mid)
        }
    }

    private class PanelBinding(
        parent: ViewGroup,
        prefix: String,
        pool: RecyclerView.RecycledViewPool,
        onPosterClick: (Long) -> Unit,
        private val onCategoryClick: (Long) -> Unit,
        private val onHotBoardMore: () -> Unit,
    ) {
        val root: View = parent.findViewById(
            if (prefix == "left") R.id.home_panel_left else R.id.home_panel_right,
        )
        private val title: TextView = root.findViewById(
            if (prefix == "left") R.id.home_panel_left_title else R.id.home_panel_right_title,
        )
        private val subtitle: TextView = root.findViewById(
            if (prefix == "left") R.id.home_panel_left_subtitle else R.id.home_panel_right_subtitle,
        )
        private val more: Button = root.findViewById(
            if (prefix == "left") R.id.home_panel_left_more else R.id.home_panel_right_more,
        )
        private val posters: RecyclerView = root.findViewById(
            if (prefix == "left") R.id.home_panel_left_posters else R.id.home_panel_right_posters,
        )
        private val adapter = FilmCardAdapter(onPosterClick, spanCount = 3)
        private var categoryId: Long? = null
        private var isHotBoard = false

        init {
            posters.layoutManager = BoundaryHorizontalLayoutManager(root.context).apply {
                initialPrefetchItemCount = 3
            }
            posters.adapter = adapter
            posters.setRecycledViewPool(pool)
            posters.itemAnimator = null
            more.installTvFocusAnimation()
            // 热榜面板的「更多」走热榜页；分类面板的「更多」仍进分类库（M6 Task 35）
            more.setOnClickListener {
                if (isHotBoard) onHotBoardMore() else categoryId?.let(onCategoryClick)
            }
        }

        fun bind(panel: HomeSectionItem) {
            root.setBackgroundResource(
                when (panel.tone) {
                    HomePanelTone.CYAN -> R.drawable.jc_tv_panel_cyan
                    HomePanelTone.AMBER -> R.drawable.jc_tv_panel_amber
                    HomePanelTone.PURPLE -> R.drawable.jc_tv_panel_purple
                },
            )
            title.text = panel.title
            subtitle.text = panel.subtitle
            categoryId = panel.categoryId
            isHotBoard = panel.isHotBoard
            more.isVisible = panel.categoryId != null || panel.isHotBoard
            // 统一叫「更多」：导航条已有「热榜」入口，面板按钮再叫「热榜」会与导航重名（用户已指出）
            more.text = "更多"
            adapter.submitList(panel.items)
        }

        fun requestPosterFocus(mid: Long): Boolean {
            val position = adapter.currentList.indexOfFirst { it.mid == mid }
            if (position < 0) return false
            posters.scrollToPosition(position)
            posters.post {
                posters.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus()
            }
            return true
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<HomeSectionPair>() {
        override fun areItemsTheSame(oldItem: HomeSectionPair, newItem: HomeSectionPair) =
            oldItem.left.stableKey == newItem.left.stableKey &&
                oldItem.right?.stableKey == newItem.right?.stableKey

        override fun areContentsTheSame(oldItem: HomeSectionPair, newItem: HomeSectionPair) =
            oldItem == newItem
    }
}
