package com.jerocine.tv.ui.view

import com.jerocine.shell.vm.HomeNavItem

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.R
import com.jerocine.shell.data.ServiceLocator

class HomeNavAdapter(
    private val onClick: (com.jerocine.shell.vm.HomeNavItem) -> Unit,
) : ListAdapter<HomeNavItem, HomeNavAdapter.ViewHolder>(DiffCallback) {

    /**
     * 当前页对应的导航项位置（-1 = 没有匹配项，例如进了搜索/详情这类非分类页）。
     * 2026-12-13 第 5 条：选中项要高亮并加深颜色 —— 需要宿主在切换页面时告知。
     */
    private var selectedPosition: Int = 0

    /** 由宿主在导航/页面切换后调用；越界或相同位置会被忽略，不触发无谓重绘 */
    fun select(position: Int) {
        val next = if (position in 0 until itemCount) position else -1
        if (next == selectedPosition) return
        val prev = selectedPosition
        selectedPosition = next
        if (prev >= 0) notifyItemChanged(prev)
        if (next >= 0) notifyItemChanged(next)
    }

    fun selectedPosition(): Int = selectedPosition
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_home_nav, parent, false)
        return ViewHolder(view, onClick)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position), position == selectedPosition)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.itemView.resetTvFocusAnimation()
    }

    class ViewHolder(
        itemView: View,
        private val onClick: (com.jerocine.shell.vm.HomeNavItem) -> Unit,
    ) : RecyclerView.ViewHolder(itemView) {
        private val title = itemView as TextView
        private var id = 0L
        private var bound: HomeNavItem = HomeNavItem(0, "")

        init {
            itemView.installTvFocusAnimation()
            itemView.setOnClickListener { onClick(bound) }
        }

        fun bind(item: HomeNavItem, selected: Boolean) {
            bound = item
            id = item.id
            title.text = item.title
            itemView.contentDescription = "打开${item.title}"
            // 选中项：更亮的字重 + 白字（未选中用次要色），背景由 jc_tv_nav_item 的 selected 分支给
            itemView.isSelected = selected
            // 选中 = 白底（用户第 6 条）→ 文字必须转深色，否则白底白字看不见
            title.setTextColor(
                androidx.core.content.ContextCompat.getColor(
                    itemView.context,
                    if (selected) com.jerocine.player.R.color.jc_bg else R.color.jc_tv_text_secondary,
                ),
            )
            title.alpha = if (selected) 1f else 0.82f
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<HomeNavItem>() {
        override fun areItemsTheSame(oldItem: HomeNavItem, newItem: HomeNavItem) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: HomeNavItem, newItem: HomeNavItem) = oldItem == newItem
    }
}
