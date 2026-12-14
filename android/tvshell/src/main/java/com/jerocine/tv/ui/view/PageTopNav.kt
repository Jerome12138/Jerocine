package com.jerocine.tv.ui.view

import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.vm.HomeNavItem
import com.jerocine.shell.vm.HomeNavTarget
import com.jerocine.shell.vm.mapHomeNavigationFromCategories
import kotlinx.coroutines.launch

/**
 * 非首页页面复用首页顶栏导航（2026-12-13 用户要求）。
 *
 * 为什么抽出来：分类页/热榜页原先各自有一条「返回按钮 + 标题」行，而首页顶部是
 * 胶囊导航栏 —— 两种顶部样式并存，看起来不一致。用户要求这三处统一成首页那种导航栏，
 * 于是把「取分类 → 构造导航项 → 绑定点击 → 标记选中」这段逻辑收在这里，
 * 两个页面各调一次即可，不必各写一遍（避免又出现「一处改了一处没改」）。
 *
 * **返回按钮被替换掉 ≠ 不能返回**：系统的返回键/手势仍然走 Activity 的
 * onBackPressedDispatcher，行为不变；顶部导航栏里点「首页」可以直接回首页。
 *
 * 「当前分类不在导航里就补一项」：导航栏只放前 4 个一级分类（与首页一致）。
 * 用户点进「短剧」这类不在前 4 的分类时，就在导航栏**最右侧**补一项该分类并高亮，
 * 否则用户在这个页面上看不出自己在哪个分类。离开该页就不补 —— 只是导航显示用。
 */
class PageTopNav(
    private val lifecycleOwner: LifecycleOwner,
    private val topBar: JcTopBar,
    private val onHome: () -> Unit,
    private val onCategory: (Long) -> Unit,
    private val onHotBoard: () -> Unit,
) {
    private val adapter = HomeNavAdapter { item ->
        when (item.target) {
            HomeNavTarget.HOME -> onHome()
            HomeNavTarget.CATEGORY -> onCategory(item.id)
            HomeNavTarget.HOT_BOARD -> onHotBoard()
        }
    }

    /**
     * @param currentCategoryId 分类页传自己的 pid；热榜页传 null
     * @param currentCategoryName 分类名（仅当它不在前 4 个分类里、需要补一项时用）
     * @param hotBoard 本页是否是热榜页（决定高亮项）
     */
    fun bind(
        currentCategoryId: Long?,
        currentCategoryName: String?,
        hotBoard: Boolean = false,
    ) {
        val nav = topBar.navigation
        nav.layoutManager = LinearLayoutManager(nav.context, RecyclerView.HORIZONTAL, false)
        nav.adapter = adapter
        nav.itemAnimator = null
        lifecycleOwner.lifecycleScope.launch {
            // categories 走 ResponseCache，首页已经拉过时这里是内存命中，不会多一次网络
            val categories = runCatching { ServiceLocator.repository.categories() }
                .getOrDefault(emptyList())
            val items = mapHomeNavigationFromCategories(categories).toMutableList()
            val inNav = currentCategoryId != null &&
                items.any { it.target == HomeNavTarget.CATEGORY && it.id == currentCategoryId }
            if (currentCategoryId != null && !inNav) {
                items += HomeNavItem(currentCategoryId, currentCategoryName ?: "分类")
            }
            adapter.submitList(items) {
                val index = when {
                    hotBoard -> items.indexOfFirst { it.target == HomeNavTarget.HOT_BOARD }
                    currentCategoryId != null ->
                        items.indexOfFirst { it.target == HomeNavTarget.CATEGORY && it.id == currentCategoryId }
                    else -> 0
                }
                adapter.select(index)
            }
        }
    }
}