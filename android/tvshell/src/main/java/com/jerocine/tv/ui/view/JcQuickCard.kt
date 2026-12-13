package com.jerocine.tv.ui.view

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.view.isVisible
import com.jerocine.shell.motion.FocusMotion
import com.jerocine.tv.R

/**
 * 首页金刚区单卡组件（2026-12-12）。
 *
 * 抽它的原因：首页那一排 6 个功能卡此前在 XML 里各自重复「文本区（标题+副标题）+ 图标」三层结构，
 * 共 18 个标签行。加一张新卡要抄一整段，改字号要改 6 处 —— 与影片卡当初的问题同源（卡片散着实现）。
 *
 * 现在调用方只管「id + 渐变底 + 间距」，内容通过 [bind] 给：
 * ```
 * <com.jerocine.tv.ui.view.JcQuickCard
 *     android:id="@+id/home_quick_history"
 *     style="@style/HomeQuickCard"
 *     android:background="@drawable/jc_tv_quick_history" />
 * ```
 *
 * 尺寸走 style（HomeQuickCard 现在用 `jc_quick_card_h`），比原来写死的 72dp 更矮一档：
 * 用户反馈「底部的操作栏留的太高了」。电视上一屏要尽量多留内容，功能卡 60dp 足够放
 * 「标题 15sp + 副标题 13sp」两行。
 */
class JcQuickCard @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    private val title: TextView
    private val subtitle: TextView
    private val icon: ImageView

    init {
        LayoutInflater.from(context).inflate(R.layout.view_quick_card, this, true)
        title = findViewById(R.id.quick_title)
        subtitle = findViewById(R.id.quick_subtitle)
        icon = findViewById(R.id.quick_icon)
        isClickable = true
        isFocusable = true
        // 焦点动画与卡片/按钮共用一套（聚焦放大 + 抬高），不在这里另写参数
        installTvFocusAnimation()
    }

    /**
     * @param iconRes 右侧图标；0 表示不要图标
     * @param subtitleText 副标题；空串会隐藏该行（避免空行占位把标题顶偏）
     */
    fun bind(@DrawableRes iconRes: Int, titleText: String, subtitleText: String) {
        title.text = titleText
        subtitle.text = subtitleText
        subtitle.isVisible = subtitleText.isNotEmpty()
        if (iconRes != 0) {
            icon.setImageResource(iconRes)
            icon.isVisible = true
        } else {
            icon.isVisible = false
        }
    }

    /**
     * 「我的」卡片的**标题**会随登录态变化：
     * 未登录显示「登录」（点进去就是扫码弹层），已登录才显示「我的」。
     * 标题若一直写「我的」，未登录用户看不出这张卡是登录入口。
     */
    fun setTitle(text: String) {
        title.text = text
    }

    /** 「我的」卡片的副标题会随登录态变化 */
    fun setSubtitle(text: String) {
        subtitle.text = text
        subtitle.isVisible = text.isNotEmpty()
    }
}