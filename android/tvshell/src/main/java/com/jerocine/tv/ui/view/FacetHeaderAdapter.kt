package com.jerocine.tv.ui.view

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.R

/**
 * 演员页筛选行的**头部适配器**（2026-12-13）。
 *
 * 为什么做成「网格的第一个 item」而不是标题下的固定一行：
 * 用户要求筛选项也要在滚动区里 —— 固定行会一直占住一屏的高度，
 * 而且从内容按 ↑ 上去时焦点先落到那一行上（看起来像「一个能聚焦但看不见的空白」）。
 * 现在它随影片一起滚动，滚出视口后焦点自然跳过。
 *
 * 只保留「类型（分类）」一个维度：年份维度按用户要求去掉。
 * 只有一条数据（chips 为空）时整个头部不参与列表（submitList 空表）。
 */
class FacetHeaderAdapter(private val onChipClick: (FacetChip) -> Unit) :
    ListAdapter<FacetHeaderAdapter.Header, FacetHeaderAdapter.Holder>(Diff) {

    /** 头部只有一个模型：一组 chip。用一个包装类型是为了能走 ListAdapter 的 diff。 */
    data class Header(val chips: List<FacetChip>)

    fun submit(chips: List<FacetChip>) {
        submitList(if (chips.isEmpty()) emptyList() else listOf(Header(chips)))
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(
            LayoutInflater.from(parent.context)
                .inflate(R.layout.item_actor_facets_header, parent, false) as RecyclerView,
            onChipClick,
        )

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

    class Holder(
        private val row: RecyclerView,
        onChipClick: (FacetChip) -> Unit,
    ) : RecyclerView.ViewHolder(row) {
        private val chips = FacetChipAdapter(onChipClick)

        init {
            row.layoutManager = LinearLayoutManager(row.context, RecyclerView.HORIZONTAL, false)
            row.adapter = chips
            row.itemAnimator = null
            // 胶囊之间的左右「外间距」由装饰器只加在项与项之间（末项不加，右缘不顶出一截）
            row.addItemDecoration(
                CardGapDecoration(row.resources.getDimensionPixelSize(R.dimen.jc_space_3)),
            )
        }

        fun bind(header: Header) {
            chips.submitList(header.chips)
        }
    }

    private object Diff : DiffUtil.ItemCallback<Header>() {
        override fun areItemsTheSame(old: Header, new: Header) = true
        // Lint 的 DiffUtilEquals 对 `List ==` 的静态检查过不去（List 接口本身没声明 equals），
        // 这里按内容逐项比，语义明确也不会被误判。
        override fun areContentsTheSame(old: Header, new: Header): Boolean {
            if (old.chips.size != new.chips.size) return false
            return old.chips.indices.all { old.chips[it] == new.chips[it] }
        }
    }
}