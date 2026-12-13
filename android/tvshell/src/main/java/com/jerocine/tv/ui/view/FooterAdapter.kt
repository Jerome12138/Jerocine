package com.jerocine.tv.ui.view

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.R

/**
 * 列表底部的「加载中 / 没有更多了」行（2026-12-13 用户要求）。
 *
 * 为什么做成 adapter 而不是页面里一个固定 TextView：
 * 用户原话「『没有更多了』被固定在页面显示，应该放在滚动区域底部才对」——
 * 固定在页面底部的 footer 在内容不满一屏时也会显示，看起来像页面的一部分；
 * 只有作为列表的**最后一项**，它才会随内容滚到底才出现。
 *
 * 用 [ListAdapter] 而不是普通 Adapter：内容只有一行文案，但要让状态变化时
 * 只刷这一项（不 notifyDataSetChanged 导致整列表闪一下）。
 */
class FooterAdapter : ListAdapter<FooterAdapter.Text, FooterAdapter.Holder>(Diff) {

    /** 一行文案；空串 = 不显示（空列表 + 没在加载时不该留一条空白） */
    data class Text(val value: String)

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = 0L

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val tv = TextView(parent.context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            gravity = android.view.Gravity.CENTER
            val pv = context.resources.getDimensionPixelSize(R.dimen.jc_space_2)
            setPadding(0, pv, 0, pv)
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.jc_tv_text_muted))
            // 字号直接用 dimen 的像素值（COMPLEX_UNIT_PX），避免 sp 与 dp 换算再引入误差
            setTextSize(
                android.util.TypedValue.COMPLEX_UNIT_PX,
                context.resources.getDimension(R.dimen.jc_fs_xs),
            )
        }
        return Holder(tv)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.text.text = getItem(position).value
        holder.text.visibility = if (getItem(position).value.isEmpty()) View.GONE else View.VISIBLE
    }

    class Holder(val text: TextView) : RecyclerView.ViewHolder(text)

    private object Diff : DiffUtil.ItemCallback<Text>() {
        override fun areItemsTheSame(oldItem: Text, newItem: Text) = true
        override fun areContentsTheSame(oldItem: Text, newItem: Text) = oldItem == newItem
    }
}