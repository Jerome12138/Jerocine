package com.jerocine.tv.ui.view

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.R

/** 演员页筛选 chip 的一项：`label` 显示、`key` 回调（年份用 "2026"、分类用 pid 串）。 */
data class FacetChip(val key: String, val label: String, val selected: Boolean = false)

/**
 * 演员页筛选 chip 行（年份 / 分类）—— 2026-12-13 新增。
 *
 * **为什么必须有它**：演员页布局里 `actor_year_list` / `actor_category_list` 两个
 * RecyclerView 只设了 layoutManager、**从来没设 adapter**。所以即使
 * `actor_filters` 容器被设为可见，里面也永远没有内容 ——
 * 用户看到的「facets 筛选容器为什么我没看到」、以及之前那个「能聚焦但看不见」的空白位，
 * 都是这一处漏接的后果。容器里空着两个可聚焦的 RecyclerView，焦点停上去就是你看到的现象。
 *
 * 尺寸走 [R.style.JcChip] 同族（chip 档），与分类库筛选、详情标签保持同一视觉语言。
 */
class FacetChipAdapter(private val onClick: (FacetChip) -> Unit) :
    ListAdapter<FacetChip, FacetChipAdapter.Holder>(Diff) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_category_filter_chip, parent, false)
        return Holder(view as TextView, onClick)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

    class Holder(
        private val label: TextView,
        private val onClick: (FacetChip) -> Unit,
    ) : RecyclerView.ViewHolder(label) {
        private var item: FacetChip? = null

        init {
            // 筛选 chip 是横向滚动的，宽度写死一档（match_parent 会在横列表里撑成整屏）
            label.layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                label.resources.getDimensionPixelSize(R.dimen.jc_chip_height),
            )
            label.setOnClickListener { item?.let(onClick) }
        }

        fun bind(value: FacetChip) {
            item = value
            label.text = value.label
            label.isSelected = value.selected
        }
    }

    private object Diff : DiffUtil.ItemCallback<FacetChip>() {
        override fun areItemsTheSame(old: FacetChip, new: FacetChip) = old.key == new.key
        override fun areContentsTheSame(old: FacetChip, new: FacetChip) = old == new
    }
}