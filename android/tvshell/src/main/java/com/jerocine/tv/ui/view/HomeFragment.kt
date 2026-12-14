package com.jerocine.tv.ui.view

import com.jerocine.shell.vm.mapHomeSections
import com.jerocine.shell.vm.mapHomeNavigation

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.NativeShellActivity
import com.jerocine.tv.R
import com.jerocine.shell.data.HistoryItem
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.vm.HomeDashboard
import com.jerocine.shell.vm.HomeNavItem
import com.jerocine.shell.vm.HomeNavTarget
import com.jerocine.shell.vm.HomeStatePresenter
import com.jerocine.shell.vm.LiveSourcesState
import com.jerocine.shell.vm.HomeViewModel
import com.jerocine.shell.focus.FocusRestorer
import com.jerocine.shell.vm.UiState
import com.jerocine.shell.vm.deriveHomeTvDashboard
import kotlinx.coroutines.launch

class HomeFragment : Fragment(R.layout.fragment_home) {
    private val viewModel: HomeViewModel by viewModels()
    private val sectionAdapter = HomeSectionAdapter(
        onPosterClick = ::openDetail,
        onCategoryClick = ::openCategory,
        onHotBoardMore = { (requireActivity() as NativeShellActivity).openHotBoard() },
    )
    private val navAdapter = HomeNavAdapter(::openNav)
    private val headerAdapter = HomeDashboardHeaderAdapter(
        onPosterClick = ::openDetail,
        onHistory = ::openHistory,
        onFavorites = ::openFavorites,
        onCategory = ::openCategory,
        onLive = ::openLive,
        onSearch = ::openSearch,
        onAccount = ::openAccount,
        onSettings = ::openSettings,
    )
    /** 焦点记忆统一走通用器（原 focusedMid 局部逻辑已删除，避免两套记忆并存） */
    /**
     * 首页滚动/焦点锚点持有者：**必须跨 fragment 实例存活**（2026-12-13）。
     * 首页用 replace() 导航，离开即销毁、返回是全新实例 —— 放在本地字段的话
     * anchor 每次都是 null，于是每次返回都被当成首次进入、焦点回到 hero。
     */
    private val focusRestorer: FocusRestorer get() = com.jerocine.shell.focus.HomeFocusRestorer.restorer
    /** 直播源状态（独立流，晚到不影响首屏；到达后只补 header 的显隐） */
    private var liveSources: LiveSourcesState = LiveSourcesState.NotRequested
    private var dashboard: HomeDashboard? = null
    private var recent: List<HistoryItem> = emptyList()
    private var recentLoaded = false

    /** onDestroyView 里 view 已不可靠，锚点计算靠这个引用 */
    private var sectionsRef: RecyclerView? = null

    /**
     * 首页滚动锚点（2026-12-13 第 4 条）。
     *
     * 为什么另记一份：原实现靠 `onDestroyView` 里的 `findFocus()` 反推位置，
     * 而 fragment replace 时焦点已经转移，`findFocus()` 常常返回 null → 什么都没记下
     * → 返回首页被当成「首次进入」→ 滚到顶部/中间。用户看到的就是「位置总是变」。
     *
     * 现在改为**持续记录第一个可见项**（OnScrollListener 里更新），与焦点无关：
     * 只要用户滚过，位置就一定记下来。Fragment 实例留在返回栈里，字段跨视图重建有效。
     */
    /** 位置/偏移的**真实存储**在 HomeFocusRestorer（跨 fragment 实例）；这里只是读写别名 */
    private var scrollAnchorPos: Int
        get() = com.jerocine.shell.focus.HomeFocusRestorer.scrollPos
        set(v) { com.jerocine.shell.focus.HomeFocusRestorer.scrollPos = v }
    private var scrollAnchorOffset: Int
        get() = com.jerocine.shell.focus.HomeFocusRestorer.scrollOffset
        set(v) { com.jerocine.shell.focus.HomeFocusRestorer.scrollOffset = v }

    /** 是否已经做过一次滚动恢复（避免每次数据刷新都强行拉回锚点） */
    private var scrollAnchorApplied: Boolean = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val sections = view.findViewById<RecyclerView>(R.id.home_sections)
        val progress = view.findViewById<ProgressBar>(R.id.home_progress)
        val errorText = view.findViewById<TextView>(R.id.home_error_text)
        val skeleton = view.findViewById<SkeletonView>(R.id.home_skeleton)
        // 骨架行高与真实内容同源：真实卡片宽是按面板列数反算的，行高跟着列宽走，
        // 固定 238dp 会让「加载完缩一下」。这里用与 FilmCardAdapter 同一个算式，只算不支持
        // 布局变化的固定在屏幕宽上（骨架本身就是示意，不必等面板实测）。
        skeleton.rowHeightOverridePx = run {
            val res = resources
            val pagePadding = res.getDimensionPixelSize(R.dimen.jc_page_padding_horizontal)
            val panelGap = res.getDimensionPixelSize(R.dimen.jc_panel_gap)
            val panelPadding = res.getDimensionPixelSize(R.dimen.jc_panel_padding)
            val cardGap = res.getDimensionPixelSize(R.dimen.jc_poster_card_gap)
            val fallback = res.getDimensionPixelSize(R.dimen.jc_poster_row_height)
            val panelInner = (res.displayMetrics.widthPixels - pagePadding * 2 - panelGap * 2) / 2 - panelPadding * 2
            val col = com.jerocine.shell.vm.PosterMetrics.columnWidthPx(panelInner, 3, cardGap)
            com.jerocine.shell.vm.PosterMetrics.rowHeightPx(col, 0, fallback)
        }
        val retry = view.findViewById<Button>(R.id.home_retry)
        // 顶部状态栏是一个组件，现在只承载导航胶囊 ——
        // 应用名 / 收藏 / 登录都已从顶栏移除（金刚区各有入口）
        val topBar = view.findViewById<JcTopBar>(R.id.home_top_bar)
        val nav = topBar.navigation
        var contentRevealed = false
        sectionsRef = sections

        sections.layoutManager = LinearLayoutManager(requireContext())
        sections.adapter = ConcatAdapter(headerAdapter, sectionAdapter)
        sections.itemAnimator = null
        // **焦点一变就记锚点**（2026-12-13 第三次修，这次是根因）
        // 原来只在 onDestroyView 里用 `view.findFocus()` 取焦点 —— 但那时视图已经
        // 从窗口分离，findFocus() 恒为 null，于是 mid 永远记不下来。
        // 表现：滚动位置能恢复，但「哪张卡」丢了 → 恢复分支走 requestInitialFocus
        // → 焦点回到 hero。这就是「每次返回都聚焦 hero」的真正原因。
        // 改成监听整棵视图树的全局焦点变化：卡片一拿到焦点就记下 (pos, mid, offset)，
        // 离开时不需要再去问「现在焦点在哪」。
        sections.viewTreeObserver.addOnGlobalFocusChangeListener { _, newFocus ->
            val mid = newFocus?.tag as? Long ?: return@addOnGlobalFocusChangeListener
            // ⚠️ newFocus 可能**不是** RecyclerView 的直接子：hero、金刚区卡片内部、
            // 顶栏按钮都在列表项之内，`LinearLayoutManager.getPosition(view)` 会把它们的
            // `LinearLayout.LayoutParams` 强转成 `RecyclerView.LayoutParams`
            // → `ClassCastException` 直接把首页打崩（2026-12-14 真机闪退的根因）。
            // 必须先用 findContainingItemView 找到它所属的**列表项**再取位置。
            val located = ListFocusAnchor.locate(sections, newFocus)
                ?: return@addOnGlobalFocusChangeListener
            focusRestorer.record(located.first, mid, located.second)
        }
        // 持续记录第一个可见项与它的顶部偏移（见 scrollAnchorPos 注释）
        sections.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                // dy == 0（纯布局/首次排版）不记录，避免把「尚未滚动」误存成锚点
                if (dy == 0) return
                val lm = rv.layoutManager as? LinearLayoutManager ?: return
                val first = lm.findFirstVisibleItemPosition()
                if (first == RecyclerView.NO_POSITION) return
                val v = lm.findViewByPosition(first) ?: return
                scrollAnchorPos = first
                scrollAnchorOffset = v.top - rv.paddingTop
            }
        })
        nav.layoutManager = LinearLayoutManager(requireContext(), RecyclerView.HORIZONTAL, false)
        nav.adapter = navAdapter
        nav.itemAnimator = null
        // 顶栏按钮的焦点动画由 JcTopBar 自己装；retry 不在组件里，这里单独装
        retry.installTvFocusAnimation()
        retry.setOnClickListener { viewModel.refresh() }
        loadRecentOnce()
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.liveSources.collect { state ->
                    liveSources = state
                    // 已有内容时只重绘 header（visibility 变化，不重新布局、不抢焦点）
                    if (dashboard != null) submitHeader()
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    when (state) {
                        UiState.Loading -> {
                            // 骨架屏替代表态转圈（互斥，见 HomeRender.skeletonVisible）
                            val render = HomeStatePresenter.presentHome(true, null, 0)
                            skeleton.setMode(SkeletonView.Mode.ROWS)
                            skeleton.isVisible = render.skeletonVisible
                            progress.isVisible = render.progressVisible
                            sections.isVisible = render.sectionsVisible
                            errorText.isVisible = render.messageVisible
                            retry.isVisible = render.retryVisible
                        }
                        is UiState.Error -> {
                            // 错误态走统一判定：文案与空态不同，且**保留可重试入口**（回调见上方 retry.setOnClickListener）
                            val render = HomeStatePresenter.presentHome(false, RuntimeException(state.message), 0)
                            skeleton.isVisible = render.skeletonVisible
                            progress.isVisible = render.progressVisible
                            sections.isVisible = render.sectionsVisible
                            errorText.text = render.message
                            errorText.isVisible = render.messageVisible
                            retry.isVisible = render.retryVisible
                        }
                        is UiState.Success -> {
                            dashboard = state.data
                            val items = mapHomeSections(state.data)
                            val navItems = mapHomeNavigation(state.data)
                            navAdapter.submitList(navItems) { navAdapter.select(0) }
                            // 顶栏导航为空时连里面那条玻璃背景一起收起：只剩一个空胶囊与
                            // 右边的登录按钮并排，看起来像个残留的「…」（真机 2026-12-03）。
                            nav.isVisible = navItems.isNotEmpty()
                            submitHeader()
                            progress.isVisible = false
                            // 空态走统一判定：**空态不出现重试按钮**（原先 items 为空时给了重试入口，已纠偏）
                            val render = HomeStatePresenter.presentHome(false, null, items.size)
                            skeleton.isVisible = render.skeletonVisible
                            errorText.isVisible = render.messageVisible
                            errorText.text = render.message
                            retry.isVisible = render.retryVisible
                            sections.isVisible = render.sectionsVisible
                            sectionAdapter.submitList(items) {
                                sections.post {
                                    if (!contentRevealed) {
                                        contentRevealed = true
                                        sections.revealTvContent()
                                    }
                                    // 扁平后的海报 mid 序列 —— **只用于判定「有没有海报」**。
                                    // ⚠️ 不能拿它按「行下标」取 mid：这里每一项是 HomeSectionItem（一行的双面板），
                                    // 而 mids 是**扁平后的海报序列**，两者下标语义完全不同。
                                    // 早先写成 mids[posterIdx] 就是把「行下标」当「海报下标」用，
                                    // 取到的是别行（甚至第一行）的 mid → requestPosterFocus 滚到那一行并聚焦，
                                    // 表现就是「回到首页总是落在 hero / 首屏」。（2026-12-13 定位）
                                    val hasPosters = items.any { it.left.items.isNotEmpty() || it.right?.items?.isNotEmpty() == true }
                                    // 首次进入（没有锚点）**不能**跑恢复：
                                    // 决策层会把「无锚点」判成 FIRST_ITEM → 焦点给到第 0 个海报，
                                    // 而第 0 个海报在头部之下，RecyclerView 为了露出它会把整个头部
                                    // （近期历史 + hero + 金刚区）滚出视口 —— 真机首屏直接从卡片中间开始。
                                    // 首次进入的正确行为：滚回顶部、焦点交给头部（hero / 金刚区）。
                                    // 锚点优先级：滚动位置 > 离开时聚焦项的位置。
                                    // 用户可能一次都没滚过、直接按了首屏某张卡 —— 那时 scrollPos 仍是 -1，
                                    // 但 onDestroyView 记下的 anchor.position 有值。
                                    val anchor = focusRestorer.anchor
                                    val anchorPos = when {
                                        scrollAnchorPos >= 0 -> scrollAnchorPos
                                        anchor?.position != null -> anchor.position!!
                                        else -> -1
                                    }
                                    // **只恢复一次**（scrollAnchorApplied 守卫）：
                                    // 锚点是「回到本页」用的，不是「每次数据刷新都拉回去」。
                                    // 不加这道守卫时，刷新（重试/回前台重新拉数据）会把已经滚走的
                                    // 用户拽回旧锚点 —— 字段早就有，之前一直没用上。
                                    // （注：submitList 的 commit 回调是 lambda，不能用 return@submitList，
                                    //  这里用 if 包裹代替早退。）
                                    if (scrollAnchorApplied) {
                                        // 已经恢复过：什么都不做，保持用户当前看到的位置
                                    } else if (anchorPos >= 0) {
                                        scrollAnchorApplied = true
                                        val lm = sections.layoutManager as LinearLayoutManager
                                        // 位置可能因头部变化而越界，夹到合法范围
                                        val target = anchorPos.coerceIn(0, items.size.coerceAtLeast(1))
                                        // 焦点：优先按**离开时那张卡的 mid**回到它（requestPosterFocus 自己
                                        // 会按 mid 反查所在行并滚动，不需要我们用下标去猜）。
                                        // mid 为空（离开时焦点在 hero/金刚区/导航上）时只恢复滚动位置。
                                        val focusedMid = anchor?.stableId
                                        val restored = focusedMid != null && hasPosters &&
                                            sectionAdapter.requestPosterFocus(
                                                sections, focusedMid, headerAdapter.itemCount, scrollAnchorOffset,
                                            )
                                        if (!restored) {
                                            lm.scrollToPositionWithOffset(target, scrollAnchorOffset)
                                            headerAdapter.requestInitialFocus(sections)
                                        }
                                    } else {
                                        scrollAnchorApplied = true
                                        (sections.layoutManager as LinearLayoutManager)
                                            .scrollToPositionWithOffset(0, 0)
                                        headerAdapter.requestInitialFocus(sections)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        // 离开时记锚点：稳定标识 + **该项顶边相对可视区顶部的偏移**。
        // 只记标识是不够的 —— 返回时若用 scrollToPosition，会把该项对齐到视口顶部，
        // 即使回到同一部影片，可视区域也跳到别处（这就是 item7 的现象）。
        //
        // 注意不能用「首个可见项」兜底：首个可见项常常是头部（tag 为 null），
        // 那样会记出「位置取自头部、标识取自影片」的错配，恢复时直接跳错地方。
        // 焦点真的丢了就只记标识（位置留空），让决策层按标识重算。
        // 兜底：全局焦点监听已经记过锚点（见 onViewCreated 里的 addOnGlobalFocusChangeListener）。
        // 这里的 findFocus() 在 replace() 时通常为 null（视图已从窗口分离），
        // 所以**不要**指望它；有值时才覆盖更精确的 position/offset。
        val rv = sectionsRef
        val focused = view?.findFocus()
        val mid = focused?.tag as? Long
        if (rv != null && focused != null && mid != null) {
            // 同 onViewCreated 里的加固：focused 可能不是 RecyclerView 的直接子，
            // 直接 getPosition(focused) 会因 LayoutParams 类型不符而抛 ClassCastException。
            val located = ListFocusAnchor.locate(rv, focused)
            if (located != null) {
                focusRestorer.record(located.first, mid, located.second)
            } else {
                focusRestorer.record(position = null, stableId = mid)
            }
        } else if (mid != null) {
            focusRestorer.record(position = null, stableId = mid)
        }
        sectionsRef = null
        super.onDestroyView()
    }

    private fun openDetail(mid: Long) {
        focusRestorer.record(position = null, stableId = mid)
        (requireActivity() as NativeShellActivity).openDetail(mid)
    }

    /** 导航条：分类项进分类页、热榜项进热榜页（target 决定，不看 id） */
    private fun openNav(item: HomeNavItem) {
        when (item.target) {
            // 「首页」＝回到列表顶部并把焦点留在「首页」这项导航上
            // （品牌字已从顶栏移除，焦点不再转交给它；不重建页面，避免丢滚动位置与状态）
            HomeNavTarget.HOME -> {
                view?.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.home_sections)
                    ?.scrollToPosition(0)
                view?.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.home_top_bar)
                    ?.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.top_bar_nav)
                    ?.requestFocus()
            }
            HomeNavTarget.CATEGORY -> openCategory(item.id)
            HomeNavTarget.HOT_BOARD -> (requireActivity() as NativeShellActivity).openHotBoard()
        }
        // 选中态跟随点击项（2026-12-13 第 5 条）。
        // 这里只标记「用户点了哪一项」，不猜测远端页面最终停在哪：
        // 分类页/热榜页返回首页时，HomeFragment 会重新走 onCreateView，
        // 导航条回到默认的「首页」选中，与返回后实际展示的内容一致。
        val pos = navAdapter.currentList.indexOfFirst { it.id == item.id && it.target == item.target }
        if (pos >= 0) navAdapter.select(pos)
    }

    private fun openCategory(pid: Long) {
        (requireActivity() as NativeShellActivity).openCategory(pid)
    }

    /** 金刚区「直播」卡：直进原生直播播放器（不进列表页）。 */
    private fun openLive() {
        (requireActivity() as NativeShellActivity).openLive()
    }

    private fun openFavorites() {
        (requireActivity() as NativeShellActivity).openFavorites()
    }

    private fun openHistory() {
        (requireActivity() as NativeShellActivity).openHistory()
    }

    private fun openSearch() {
        (requireActivity() as NativeShellActivity).openSearch()
    }

    private fun openAccount(loggedIn: Boolean) {
        if (loggedIn) (requireActivity() as NativeShellActivity).openSettings()
        else (requireActivity() as NativeShellActivity).openLogin()
    }

    private fun openSettings() {
        (requireActivity() as NativeShellActivity).openSettings()
    }

    private fun submitHeader() {
        val value = dashboard ?: return
        // 登录态可能在本页之外改变（登录弹层返回 / 退出登录）；
        // 顶栏已无账号入口，金刚区的「我的/登录」由 HomeDashboardHeaderAdapter 每次 bind 时按
        // ServiceLocator.isLoggedIn 重新取文案，所以这里只要触发一次 header 重绘即可。
        val model = deriveHomeTvDashboard(value)
        headerAdapter.submit(
            HomeHeaderContent(
                hero = model.hero,
                heroes = model.heroes,
                recent = recent,
                firstPid = model.firstPid,
                loggedIn = ServiceLocator.isLoggedIn,
                liveSources = liveSources,
            ),
        )
    }

    private fun loadRecentOnce() {
        if (recentLoaded) return
        recentLoaded = true
        viewLifecycleOwner.lifecycleScope.launch {
            recent = runCatching {
                if (ServiceLocator.isLoggedIn) {
                    ServiceLocator.userRepository.historyList(page = 1, size = 3)
                } else {
                    ServiceLocator.tokenStore.localHistories().take(3).map { it.toHistoryItem() }
                }
            }.getOrDefault(emptyList())
            submitHeader()
        }
    }

    companion object {
        fun newInstance() = HomeFragment()
    }
}
