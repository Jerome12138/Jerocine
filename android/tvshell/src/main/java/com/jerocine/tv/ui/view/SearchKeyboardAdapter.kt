package com.jerocine.tv.ui.view

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.R
import com.jerocine.shell.data.ServiceLocator

class SearchKeyboardAdapter(
    private val keys: List<String>,
    private val onKey: (String) -> Unit,
) : RecyclerView.Adapter<SearchKeyboardAdapter.ViewHolder>() {
    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = keys[position].hashCode().toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_tv_key, parent, false)
        return ViewHolder(view, onKey)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(keys[position])

    override fun onViewRecycled(holder: ViewHolder) {
        holder.itemView.resetTvFocusAnimation()
    }

    override fun getItemCount(): Int = keys.size

    class ViewHolder(itemView: View, private val onKey: (String) -> Unit) : RecyclerView.ViewHolder(itemView) {
        private val label = itemView.findViewById<TextView>(R.id.tv_key_label)
        private val icon = itemView.findViewById<android.widget.ImageView>(R.id.tv_key_icon)
        private var key = ""

        init {
            itemView.installTvFocusAnimation()
            itemView.setOnClickListener { onKey(key) }
        }

        fun bind(value: String) {
            key = value
            label.text = value
            itemView.contentDescription = value
            // 功能键加图标（2026-12-14 用户要求）：图标在文字左侧。
            // 字母/数字键 iconRes 为 0 → 图标隐藏（复用 ViewHolder 时不能残留上一个键的图标）。
            val res = iconResFor(value)
            if (res != 0) {
                icon.setImageResource(res)
                icon.visibility = View.VISIBLE
            } else {
                icon.setImageDrawable(null)
                icon.visibility = View.GONE
            }
        }

        /** 只有三个功能键有图标；其余返回 0 表示「没有图标」 */
        private fun iconResFor(value: String): Int = when (value) {
            "退格" -> R.drawable.ic_key_backspace
            "空格" -> R.drawable.ic_key_space
            "清空" -> R.drawable.ic_key_clear
            else -> 0
        }
    }
}
