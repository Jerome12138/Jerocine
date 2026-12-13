package com.jerocine.tv.ui.view

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.jerocine.shell.vm.DetailTvMeta
import com.jerocine.tv.R

/**
 * 详情页「评分 + 标签」chips 与「元信息」行的构造（2026-12-13）。
 *
 * 为什么抽成对象而不是写在 Fragment 里：这两块的**样式**是 web 对齐的重点
 * （评分琥珀底、标签玻璃底、首项品牌渐变、元信息标签 muted 值 secondary），
 * 写在 Fragment 里只能靠真机截图验，抽出来后截图用例可以单独渲染它们。
 */
object DetailChips {

    /** 评分文案：web 显示一位小数，<=0 不显示 */
    fun scoreText(score: Double): String =
        if (score > 0.0) "★ " + String.format(java.util.Locale.US, "%.1f", score) else ""

    /**
     * 填充 chips 行。
     *
     * web 口径：
     * - `.jc-detail-tv__score`：琥珀 16% 底 + 金 + 胶囊（无描边）
     * - `.jc-tv-chip`：玻璃底 + 1px 描边 + 胶囊；**第一个**带 `.cur`（品牌渐变）
     */
    fun populateTags(row: android.view.ViewGroup, score: String, chips: List<String>) {
        row.removeAllViews()
        row.isVisible = score.isNotEmpty() || chips.isNotEmpty()
        val ctx = row.context
        if (score.isNotEmpty()) {
            row.addView(tag(ctx, score, R.drawable.jc_score_chip, R.color.jc_tv_gold, selected = false))
        }
        chips.forEachIndexed { index, label ->
            row.addView(
                tag(ctx, label, R.drawable.jc_chip_cur, R.color.jc_chip_text, selected = index == 0),
            )
        }
    }

    private fun tag(ctx: Context, label: String, bgRes: Int, colorRes: Int, selected: Boolean): TextView =
        TextView(ctx).apply {
            text = label
            setTextColor(ContextCompat.getColor(ctx, colorRes))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, ctx.resources.getDimension(R.dimen.jc_fs_sm))
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setBackgroundResource(bgRes)
            val px = ctx.resources.getDimensionPixelSize(R.dimen.jc_space_3)
            setPadding(px, 0, px, 0)
            minimumWidth = 0
            // 尺寸交给 style（JcDetailTagChip = MD 档）；**不设 margin**：
            // 间距由容器 JcFlowLayout 统一给（ViewGroup 的 layout 不处理 margin，
            // 留着它既无效又会在换用 LinearLayout 时把间距翻倍）。
            // 高度必须**显式**给 jc_detail_tag_h：之前注释写「尺寸交给 style」，
            // 但实际并没有 setStyle —— WRAP_CONTENT 下高度就是文字高度（约 20dp），
            // 胶囊看上去又扁又挤（用户第 8 条「高度稍微高一点，内间距太小」）。
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                ctx.resources.getDimensionPixelSize(R.dimen.jc_detail_tag_h),
            )
            isSelected = selected
            isFocusable = false
            isClickable = false
        }

    /**
     * 元信息：标签 muted、值 secondary，项间 20dp（web `.jc-detail-tv__meta { gap: 20px }`）。
     *
     * 用 Spannable 在单个 TextView 里表达，避免为几段文字再嵌一层 LinearLayout。
     */
    /**
     * 元信息行。
     *
     * @param hotBadge 豆瓣热度文案（如「豆瓣·热门综艺 No.2」），空则不追加热度项。
     *   web 把热度单独排一行；这里合并进同一行 —— 电视上多一行就多占 20dp 高度，
     *   而两者语义都是「这部片的元信息」，合并后与水印/上映并列更省地方。
     */
    fun buildMeta(ctx: Context, meta: List<DetailTvMeta>, hotBadge: String = ""): CharSequence {
        val items = if (hotBadge.isBlank()) meta else meta + DetailTvMeta("热度", hotBadge)
        if (items.isEmpty()) return ""
        val labelColor = ContextCompat.getColor(ctx, R.color.jc_tv_text_muted)
        val sb = SpannableStringBuilder()
        items.forEachIndexed { index, item ->
            if (index > 0) sb.append("    ")
            val start = sb.length
            sb.append(item.label).append(" ")
            sb.setSpan(
                ForegroundColorSpan(labelColor),
                start, sb.length, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            sb.append(item.value)
        }
        return sb
    }
}