package com.jerocine.tv.ui.view

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.R

/**
 * 首页顶部状态栏组件（2026-12-12）。
 *
 * 抽它的原因：这段三段式（品牌 / 导航胶囊 / 5 个操作）此前内联在 fragment_home.xml 里近 90 行，
 * 每个操作按钮的样式、间距、焦点动画都在宿主里复述；加/减一个入口要同时改 XML 与 Fragment。
 *
 * 用法：
 * ```
 * val topBar = view.findViewById<JcTopBar>(R.id.home_top_bar)
 * topBar.navigation.adapter = navAdapter
 * topBar.login.text = if (loggedIn) "我的" else "登录"
 * topBar.search.setOnClickListener { ... }
 * ```
 *
 * 尺寸口径（真机 853dp 视口下尺寸吃紧，所以都走令牌、可整体调）：
 * 品牌 = `jc_fs_md`(22sp)、导航胶囊 = `jc_home_nav_*`、操作按钮 = `JcIconButton`(40dp) + `JcTextButton`。
 */
class JcTopBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    val brand: TextView
    /** 导航胶囊列表（由宿主注入 adapter/数据） */
    val navigation: RecyclerView
    val login: Button
    val search: ImageButton
    val history: ImageButton
    val favorites: ImageButton
    val settings: ImageButton

    init {
        orientation = HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        LayoutInflater.from(context).inflate(R.layout.view_top_bar, this, true)
        brand = findViewById(R.id.top_bar_brand)
        navigation = findViewById(R.id.top_bar_nav)
        login = findViewById(R.id.top_bar_login)
        search = findViewById(R.id.top_bar_search)
        history = findViewById(R.id.top_bar_history)
        favorites = findViewById(R.id.top_bar_favorites)
        settings = findViewById(R.id.top_bar_settings)
        // 图标按钮与文字按钮的聚焦动画统一在这里装，宿主不再逐个 install
        listOf(login, search, history, favorites, settings).forEach { it.installTvFocusAnimation() }
    }
}