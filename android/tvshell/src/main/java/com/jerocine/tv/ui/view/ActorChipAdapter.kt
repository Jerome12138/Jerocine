package com.jerocine.tv.ui.view

import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.R

/**
 * 演职人员条目（2026-12-13 用户第 1 条：圆圈 + 圆内 2×2 姓名）。
 *
 * @param name 姓名
 * @param role 角色标签（导演 / 主演）
 */
data class ActorPerson(val name: String, val role: String)

/**
 * 详情页「演职人员」横向条。
 *
 * 对齐 web 非 TV 版 `FilmDetailView.vue` 的 `.jc-detail__person`：
 * - 圆圈底色按**姓名哈希**从 8 组渐变里取，同一个人每次都是同一个颜色
 *   （web 的 personGradient，哈希算法逐行照搬，含 32 位截断）；
 * - 圈内显示姓名**前 4 个字**，靠外层固定宽 + 自动换行排成 2×2（web 是
 *   `slice(0,4)` + `max-width: 2.1em; word-break: break-all`）；
 * - 圈下：姓名（13sp）+ 角色（11sp 次要色）。
 */
class ActorChipAdapter(private val onClick: (String) -> Unit) :
    ListAdapter<ActorPerson, ActorChipAdapter.Holder>(Diff) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_actor_chip, parent, false), onClick)

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

    class Holder(itemView: View, private val onClick: (String) -> Unit) : RecyclerView.ViewHolder(itemView) {
        /** 外圈（只画圆角 + 聚焦白描边），尺寸固定 */
        private val avatar: View = itemView.findViewById(R.id.actor_chip_avatar)
        /** 渐变填充层：渐变设在这一层，不能设在 avatar 上（会冲掉 avatar 的聚焦态） */
        private val avatarFill: View = itemView.findViewById(R.id.actor_chip_avatar_fill)
        /** 圈内文本（限宽 2 字 → 4 字排成 2×2） */
        private val avatarText: TextView = itemView.findViewById(R.id.actor_chip_avatar_text)
        private val name: TextView = itemView.findViewById(R.id.actor_chip_name)
        private val role: TextView = itemView.findViewById(R.id.actor_chip_role)

        init {
            // 描边走 foreground：background 会被内层渐变填充盖住（真机上「选中没白边」的真因）。
            // 显式调 FrameLayout.setForeground（API 1），不用 Kotlin 的 foreground 合成属性
            // ——后者会解析到 View.setForeground(API 23)，被 NewApi 门禁拦下。
            (avatar as android.widget.FrameLayout).setForeground(
                androidx.core.content.ContextCompat.getDrawable(
                    itemView.context,
                    R.drawable.jc_actor_avatar_ring,
                ),
            )
        }

        fun bind(person: ActorPerson) {
            val trimmed = person.name.trim()
            // 圈内前 4 字（web personInitial 同口径）；空名回落「?」
            avatarText.text = if (trimmed.isEmpty()) "?" else trimmed.take(4)
            name.text = trimmed
            // 圈底渐变：先铺渐变，再套 jc_actor_avatar_bg 的描边/形状语义。
            // 用 GradientDrawable 程序化创建，避免为 8 组渐变各建一个 drawable 资源。
            // 渐变设在**填充层**上，不动 avatar 的 background ——
            // avatar 那层是 jc_actor_avatar_bg（带 state_focused 白描边），
            // 早先在这里直接 `avatar.background = ...` 把它冲掉了，选中时毫无反馈。
            avatarFill.background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                PERSON_GRADIENTS[gradientIndex(trimmed)],
            ).apply { shape = GradientDrawable.OVAL }

            role.text = person.role
            role.isVisible = person.role.isNotBlank()
            // 无障碍：读「姓名，角色」，别让 TalkBack 读成圈里的碎片字
            itemView.contentDescription =
                if (person.role.isBlank()) trimmed else "$trimmed，${person.role}"
            itemView.setOnClickListener { onClick(person.name) }
        }
    }

    companion object {

        /**
         * 8 组渐变，逐项对齐 web `PERSON_GRADIENTS`（FilmDetailView.vue）。
         * 每组是 [起始色, 结束色]，方向左上→右下（web 是 135deg）。
         */
        private val PERSON_GRADIENTS: Array<IntArray> = arrayOf(
            intArrayOf(0xFF9B49E7.toInt(), 0xFF4AD1E5.toInt()),
            intArrayOf(0xFFF59E0B.toInt(), 0xFFE50914.toInt()),
            intArrayOf(0xFF22C55E.toInt(), 0xFF4AD1E5.toInt()),
            intArrayOf(0xFF3B82F6.toInt(), 0xFF9B49E7.toInt()),
            intArrayOf(0xFFEF4444.toInt(), 0xFFF59E0B.toInt()),
            intArrayOf(0xFF06B6D4.toInt(), 0xFF6366F1.toInt()),
            intArrayOf(0xFFEC4899.toInt(), 0xFFF59E0B.toInt()),
            intArrayOf(0xFF14B8A6.toInt(), 0xFF4AD1E5.toInt()),
        )

        /**
         * 姓名 → 渐变下标，逐行照搬 web：
         * `h = (h*31 + charCode) & 0xFFFFFFFF; PERSON_GRADIENTS[abs(h) % len]`
         *
         * 用 Long + `and 0xFFFFFFFF` 模拟 JS 的 32 位截断（Int 溢出在 Kotlin 是补码，
         * 0x80000000 取 abs 仍是负数，取模结果会和 JS 不一致）。
         */
        fun gradientIndex(name: String): Int {
            var h = 0L
            for (ch in name) h = (h * 31 + ch.code) and 0xFFFFFFFFL
            return (h % PERSON_GRADIENTS.size).toInt()
        }
    }

    private object Diff : DiffUtil.ItemCallback<ActorPerson>() {
        override fun areItemsTheSame(oldItem: ActorPerson, newItem: ActorPerson) = oldItem.name == newItem.name
        override fun areContentsTheSame(oldItem: ActorPerson, newItem: ActorPerson) = oldItem == newItem
    }
}