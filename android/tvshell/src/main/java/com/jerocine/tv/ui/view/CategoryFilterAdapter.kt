package com.jerocine.tv.ui.view

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.R
import com.jerocine.shell.data.FilterTag
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.vm.CategoryFilterGroup

/** 左栏每组内一行放几个筛选项（2026-12-14 由 3 改 4，左右栏宽度不变） */
internal const val FILTER_COLUMNS = 4

/**
 * 一组筛选项要占几行（纯函数，便于单测）。
 *
 * 2026-12-15 修正：原实现写死 `(size + 2) / 3` —— 列数改成 4 之后，
 * 8 个选项会被算成 3 行（实际 2 行），每组下方多出一整行空白，
 * 用户看到的就是「各筛选模块之间上下间距太大」。
 */
internal fun filterRowsFor(count: Int, columns: Int = FILTER_COLUMNS): Int {
    if (count <= 0 || columns <= 0) return 0
    return (count + columns - 1) / columns
}
class CategoryFilterAdapter(
    private val onSelect: (String, String) -> Unit,
) : ListAdapter<CategoryFilterGroup, CategoryFilterAdapter.ViewHolder>(GroupDiff) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_category_filter_group, parent, false)
        return ViewHolder(view, onSelect)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(getItem(position))

    class ViewHolder(itemView: View, onSelect: (String, String) -> Unit) :
        RecyclerView.ViewHolder(itemView) {
        private val title = itemView.findViewById<TextView>(R.id.category_filter_group_title)
        private val options = itemView.findViewById<RecyclerView>(R.id.category_filter_options)
        private val adapter = FilterOptionAdapter(onSelect)

        init {
            // 一行 4 个（2026-12-14 用户：片库左栏筛选项改为一行 4 个）
            // 左右栏宽度不变，靠收窄胶囊内部左右内距腾出空间（见 item_category_filter_chip）
            //
            // 边界拦截两个开关都关（2026-12-15 修）：这是**嵌在竖向筛选列里的四列小网格**，
            // 它右侧是结果网格、下方是下一组 —— 一旦按内容网格的规则拦掉行末 →／组末 ↓，
            // 用户就被困在单个筛选组里（用户报「上下没法跳转、也没法左右跳到右栏」）。
            options.layoutManager = BoundaryGridLayoutManager(
                itemView.context,
                FILTER_COLUMNS,
                blockColumnEnd = false,
                blockRowEndDown = false,
            )
            // 胶囊的上/下/左/右间距都留出来（2026-12-13 用户要求）。
            // 用双向装饰器：只加在项与项之间，末列/末行不加，四周因此对称。
            options.addItemDecoration(
                GridGapDecoration(itemView.resources.getDimensionPixelSize(R.dimen.jc_space_2)),
            )
            options.adapter = adapter
            options.itemAnimator = null
        }

        fun bind(group: CategoryFilterGroup) {
            title.text = group.title
            adapter.bindGroup(group.key, group.current, group.options)
            options.layoutParams = options.layoutParams.apply {
                // 行高必须与**胶囊实际高 + 项间 gap** 同源（2026-12-13 修）。
                // 原来写死 48dp，是按旧的 40dp 胶囊估的；胶囊改成 32dp 后，
                // 每行多出 16dp 空白 —— 正是用户反馈「类型区域上下间距还是大」的来源之一。
                // 现在从 dimen 取，组件尺寸一变这里自动跟上。
                val chipH = itemView.resources.getDimensionPixelSize(R.dimen.jc_btn_h_sm)
                val rowGap = itemView.resources.getDimensionPixelSize(R.dimen.jc_space_2)
                // 行数按当前列数算（2026-12-15 修，原写死 3 → 见 filterRowsFor 注释）
                val rows = filterRowsFor(group.options.size)
                // 末行没有「下 gap」（GridGapDecoration 只加在项间），所以少算一份
                height = rows * chipH + (rows - 1).coerceAtLeast(0) * rowGap
            }
        }
    }

    private object GroupDiff : DiffUtil.ItemCallback<CategoryFilterGroup>() {
        override fun areItemsTheSame(oldItem: CategoryFilterGroup, newItem: CategoryFilterGroup) =
            oldItem.key == newItem.key
        override fun areContentsTheSame(oldItem: CategoryFilterGroup, newItem: CategoryFilterGroup) =
            oldItem == newItem
    }
}

private class FilterOptionAdapter(
    private val onSelect: (String, String) -> Unit,
) : ListAdapter<FilterTag, FilterOptionAdapter.ViewHolder>(OptionDiff) {
    private var key = ""
    private var current = ""

    fun bindGroup(key: String, current: String, options: List<FilterTag>) {
        this.key = key
        this.current = current
        submitList(options)
        notifyItemRangeChanged(0, itemCount)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_category_filter_chip, parent, false) as TextView
        return ViewHolder(view) { value -> onSelect(key, value) }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position), current)
    }

    class ViewHolder(
        private val label: TextView,
        onClick: (String) -> Unit,
    ) : RecyclerView.ViewHolder(label) {
        private var value = ""

        init {
            label.installTvFocusAnimation()
            label.setOnClickListener { onClick(value) }
        }

        fun bind(option: FilterTag, current: String) {
            value = option.value
            label.text = option.name
            label.isSelected = option.value == current
        }
    }

    private object OptionDiff : DiffUtil.ItemCallback<FilterTag>() {
        override fun areItemsTheSame(oldItem: FilterTag, newItem: FilterTag) = oldItem.value == newItem.value
        override fun areContentsTheSame(oldItem: FilterTag, newItem: FilterTag) = oldItem == newItem
    }

}
