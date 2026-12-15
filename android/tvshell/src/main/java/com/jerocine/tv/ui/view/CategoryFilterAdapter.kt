package com.jerocine.tv.ui.view

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.shell.vm.CategoryFilterGroup
import com.jerocine.shell.vm.CategoryFilterRow
import com.jerocine.shell.vm.categoryFilterRows
import com.jerocine.tv.R

/** 左栏一行放几个筛选项（2026-12-14 由 3 改 4，左右栏宽度不变） */
internal const val FILTER_COLUMNS = 4

/**
 * 片库左栏筛选列表（2026-12-15 改为**单列表**）。
 *
 * ## 为什么不再嵌套
 *
 * 原来是 `RecyclerView(竖向) → 每组一个 item → item 内再套 RecyclerView(4 列 chip)`，
 * 一页 7 个嵌套 RecyclerView。每个嵌套列表都是**独立焦点域**：
 * D-pad 在"组内最后一行按 ↓"时，框架在子列表里找不到下一行，又不肯跨出子列表 ——
 * 真机日志实测：按一次 ↓ 之后焦点就离开了整个筛选列表。用户看到的
 * 「只能切一个筛选组，继续没作用了」「排序项怎么没了」都是这一个原因。
 *
 * 现在整页只有一个列表：**组标题行 spanSize = 列数（跨整行）**，chip 各占 1 列。
 * 上下左右全在同一焦点域内，由框架原生处理，不需要任何跨容器补丁，
 * 列表也能随焦点正常滚动（排序组是第 6 组，靠滚动才看得到）。
 */
class CategoryFilterAdapter(
    private val onSelect: (String, String) -> Unit,
) : ListAdapter<CategoryFilterRow, CategoryFilterAdapter.ViewHolder>(RowDiff) {

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is CategoryFilterRow.Title -> TYPE_TITLE
        else -> TYPE_CHIP
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_TITLE) {
            ViewHolder(inflater.inflate(R.layout.item_category_filter_group_title, parent, false))
        } else {
            ViewHolder(inflater.inflate(R.layout.item_category_filter_chip, parent, false))
        }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is CategoryFilterRow.Title -> holder.bindTitle(row)
            is CategoryFilterRow.Chip -> holder.bindChip(row, onSelect)
        }
    }

    /** 标题行与 chip 共用一种 ViewHolder：两者都是 TextView，只是绑定方式不同 */
    class ViewHolder(itemView: android.view.View) : RecyclerView.ViewHolder(itemView) {
        private val label = itemView as TextView
        private var value = ""
        private var key = ""
        private var clickBound = false

        fun bindTitle(row: CategoryFilterRow.Title) {
            label.text = row.text
            label.isSelected = false
        }

        fun bindChip(row: CategoryFilterRow.Chip, onSelect: (String, String) -> Unit) {
            key = row.key
            value = row.tag.value
            label.text = row.tag.name
            label.isSelected = row.selected
            if (!clickBound) {
                clickBound = true
                label.installTvFocusAnimation()
                label.setOnClickListener { onSelect(key, value) }
            }
        }
    }

    private object RowDiff : DiffUtil.ItemCallback<CategoryFilterRow>() {
        override fun areItemsTheSame(oldItem: CategoryFilterRow, newItem: CategoryFilterRow): Boolean =
            when {
                oldItem is CategoryFilterRow.Title && newItem is CategoryFilterRow.Title ->
                    oldItem.key == newItem.key
                oldItem is CategoryFilterRow.Chip && newItem is CategoryFilterRow.Chip ->
                    oldItem.key == newItem.key && oldItem.tag.value == newItem.tag.value
                else -> false
            }

        // 逐项比字段，不写 `oldItem == newItem`：
        // lint 的 DiffUtilEquals 看不到 sealed interface 的 equals（实现类才是 data class），
        // 会误报"equals() is not implemented"。逐项比既过 lint 也把比较口径写死。
        override fun areContentsTheSame(oldItem: CategoryFilterRow, newItem: CategoryFilterRow): Boolean =
            when {
                oldItem is CategoryFilterRow.Title && newItem is CategoryFilterRow.Title ->
                    oldItem.key == newItem.key && oldItem.text == newItem.text
                oldItem is CategoryFilterRow.Chip && newItem is CategoryFilterRow.Chip ->
                    oldItem.key == newItem.key &&
                        oldItem.selected == newItem.selected &&
                        oldItem.tag.name == newItem.tag.name &&
                        oldItem.tag.value == newItem.tag.value
                else -> false
            }
    }

    /** 宿主入口：提交「按组」的数据，内部摊平成单列表的行 */
    fun submitGroups(groups: List<CategoryFilterGroup>) {
        submitList(categoryFilterRows(groups))
    }

    companion object {
        const val TYPE_TITLE = 0
        const val TYPE_CHIP = 1
    }
}
