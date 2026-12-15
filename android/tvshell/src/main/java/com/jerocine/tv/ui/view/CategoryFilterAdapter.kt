package com.jerocine.tv.ui.view

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.shell.data.FilterTag
import com.jerocine.shell.vm.CategoryFilterGroup
import com.jerocine.tv.R

/**
 * 片库左栏的筛选列表（2026-12⁻15 第三版）。
 *
 * ## 三版的演进与各自踩的坑
 *
 * ① **每组一个 item + 组内嵌套 RecyclerView(4 列网格)**：嵌套列表是独立焦点域，
 *    D-pad 在组末走不出去 → 「只能切一个筛选组」。
 * ② **整列摊平成单列表（4 列网格 + 组标题跨整行）**：焦点通了，但网格格子定宽，
 *    文字一长就被省略号吃掉 → 用户第 7 条「文字超出时应该把胶囊加宽，不要隐藏」。
 * ③ **本版：仍然是单列表，但每组一个 item，组内用 [JcFlowLayout] 流式排布**。
 *    JcFlowLayout 是普通 ViewGroup（不拦截焦点搜索），所以 ① 的问题不再出现；
 *    胶囊 `wrap_content + minWidth`，文字长就变宽，不截断。
 */
class CategoryFilterAdapter(
    private val onSelect: (String, String) -> Unit,
) : ListAdapter<CategoryFilterGroup, CategoryFilterAdapter.ViewHolder>(GroupDiff) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_category_filter_group_flow, parent, false) as ViewGroup
        // 行级放开裁切：胶囊聚焦放大 1.05 的边要落在行的 padding 里（见 FocusOverflow）
        FocusOverflow.allowOverflowRow(view)
        return ViewHolder(view, onSelect)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class ViewHolder(
        private val row: ViewGroup,
        private val onSelect: (String, String) -> Unit,
    ) : RecyclerView.ViewHolder(row) {
        private val title: TextView = row.findViewById(R.id.category_filter_group_title)
        private val flow: ViewGroup = row.findViewById(R.id.category_filter_group_flow)
        private var key = ""
        private var current = ""

        /** 复用已建的胶囊视图：每次绑定重建会产生大量临时对象，也会打断焦点稳定 */
        private val chips = mutableListOf<TextView>()

        fun bind(group: CategoryFilterGroup) {
            key = group.key
            current = group.current
            title.text = group.title
            val count = group.options.size
            while (chips.size < count) {
                val chip = LayoutInflater.from(row.context)
                    .inflate(R.layout.item_category_filter_chip_flow, flow, false) as TextView
                chip.installTvFocusAnimation()
                flow.addView(chip)
                chips.add(chip)
            }
            for (i in chips.indices) {
                val chip = chips[i]
                if (i >= count) {
                    chip.visibility = View.GONE
                    continue
                }
                val option: FilterTag = group.options[i]
                chip.visibility = View.VISIBLE
                chip.text = option.name
                chip.isSelected = option.value == current
                chip.setOnClickListener { onSelect(key, option.value) }
            }
            flow.requestLayout()
        }
    }

    private object GroupDiff : DiffUtil.ItemCallback<CategoryFilterGroup>() {
        override fun areItemsTheSame(oldItem: CategoryFilterGroup, newItem: CategoryFilterGroup) =
            oldItem.key == newItem.key

        // 逐项比字段、**不写 `options == options`**：lint 的 DiffUtilEquals 看不到
        // `List<FilterTag>` 里的元素 equals（FilterTag 不是 data class），会误报。
        // 逐项比也把"什么算内容变化"写死在这里。
        override fun areContentsTheSame(oldItem: CategoryFilterGroup, newItem: CategoryFilterGroup): Boolean {
            if (oldItem.key != newItem.key) return false
            if (oldItem.title != newItem.title) return false
            if (oldItem.current != newItem.current) return false
            if (oldItem.options.size != newItem.options.size) return false
            for (i in oldItem.options.indices) {
                val a = oldItem.options[i]
                val b = newItem.options[i]
                if (a.name != b.name || a.value != b.value) return false
            }
            return true
        }
    }

    /** 宿主入口：提交「按组」的数据 */
    fun submitGroups(groups: List<CategoryFilterGroup>) {
        submitList(groups)
    }
}
