package com.jerocine.tv.ui.view

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.R

/**
 * 详情页演员条（2026-12-13 改为「圆圈 + 姓名」）。
 *
 * 圈内放姓名**首字**当头像：后端只给姓名串、没有 headshot，与其画空占位圈，
 * 不如用首字（通讯录/群成员那一套做法），一眼能分辨且不会被当成「图没加载出来」。
 * 姓名全称放在圈下方，过长时省略（maxWidth 由 item_actor_chip.xml 的令牌控制）。
 */
class ActorChipAdapter(private val onClick: (String) -> Unit) :
    ListAdapter<String, ActorChipAdapter.Holder>(Diff) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_actor_chip, parent, false), onClick)

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

    class Holder(itemView: View, private val onClick: (String) -> Unit) : RecyclerView.ViewHolder(itemView) {
        private val avatar: TextView = itemView.findViewById(R.id.actor_chip_avatar)
        private val name: TextView = itemView.findViewById(R.id.actor_chip_name)

        fun bind(value: String) {
            // 首字：先按码点取（中文一字=一个 char 没问题，但英文名/emoji 名要防拆半个代理对）
            val trimmed = value.trim()
            avatar.text = if (trimmed.isEmpty()) "?" else trimmed.substring(0, trimmed.offsetByCodePoints(0, 1))
            name.text = trimmed
            // 无障碍：TalkBack 读完整姓名，别读成孤零零一个首字
            itemView.contentDescription = trimmed
            itemView.setOnClickListener { onClick(value) }
        }
    }

    private object Diff : DiffUtil.ItemCallback<String>() {
        override fun areItemsTheSame(oldItem: String, newItem: String) = oldItem == newItem
        override fun areContentsTheSame(oldItem: String, newItem: String) = oldItem == newItem
    }
}
