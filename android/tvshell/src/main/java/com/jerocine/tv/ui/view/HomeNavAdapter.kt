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
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_home_nav, parent, false)
        return ViewHolder(view, onClick)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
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

        fun bind(item: HomeNavItem) {
            bound = item
            id = item.id
            title.text = item.title
            itemView.contentDescription = "打开${item.title}"
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<HomeNavItem>() {
        override fun areItemsTheSame(oldItem: HomeNavItem, newItem: HomeNavItem) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: HomeNavItem, newItem: HomeNavItem) = oldItem == newItem
    }
}
