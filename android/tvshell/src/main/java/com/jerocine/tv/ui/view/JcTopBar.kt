package com.jerocine.tv.ui.view

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.R

/**
 * 首页顶部状态栏组件（2026-12-12）。
 *
 * 抽它的原因：这段内容此前内联在 fragment_home.xml 里，每个入口的样式、间距、焦点动画
 * 都在宿主里复述；加/减一个入口要同时改 XML 与 Fragment。
 *
 * 用法：
 * ```
 * val topBar = view.findViewById<JcTopBar>(R.id.home_top_bar)
 * topBar.navigation.adapter = navAdapter
 * ```
 *
 * 2026-12-12 起顶栏**只有导航胶囊**：左侧应用名、右侧「收藏」「登录」全部移除
 * （金刚区已有收藏卡与我的卡，顶栏重复放会挤占导航宽度）。
 * 尺寸口径：胶囊 = `jc_home_nav_*`，居中靠 layout_gravity="center"。
 */
class JcTopBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    /**
     * 导航胶囊列表（由宿主注入 adapter/数据）。
     *
     * 顶栏现在**只有这一段**：应用名、「收藏」、「登录」都去掉了 ——
     * 它们在这条页面的金刚区都有入口（收藏卡 / 我的卡），顶栏重复放会挤占导航宽度。
     */
    val navigation: RecyclerView

    init {
        // 三段式靠 layout_gravity 定位（见 view_top_bar.xml 头注释），不需要 orientation
        LayoutInflater.from(context).inflate(R.layout.view_top_bar, this, true)
        navigation = findViewById(R.id.top_bar_nav)
    }
}