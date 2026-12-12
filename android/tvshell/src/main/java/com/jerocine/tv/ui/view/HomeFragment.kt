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
        onCategory = ::openCategory,
        onLive = ::openLive,
        onSearch = ::openSearch,
        onAccount = ::openAccount,
        onSettings = ::openSettings,
    )
    /** 焦点记忆统一走通用器（原 focusedMid 局部逻辑已删除，避免两套记忆并存） */
    private val focusRestorer = FocusRestorer()
    /** 直播源状态（独立流，晚到不影响首屏；到达后只补 header 的显隐） */
    private var liveSources: LiveSourcesState = LiveSourcesState.NotRequested
    private var dashboard: HomeDashboard? = null
    private var recent: List<HistoryItem> = emptyList()
    private var recentLoaded = false

    /** onDestroyView 里 view 已不可靠，锚点计算靠这个引用 */
    private var sectionsRef: RecyclerView? = null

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
        val nav = view.findViewById<RecyclerView>(R.id.home_navigation)
        val search = view.findViewById<ImageButton>(R.id.home_search)
        val login = view.findViewById<Button>(R.id.home_login)
        val history = view.findViewById<ImageButton>(R.id.home_history)
        val favorites = view.findViewById<ImageButton>(R.id.home_favorites)
        val settings = view.findViewById<ImageButton>(R.id.home_settings)
        var contentRevealed = false
        sectionsRef = sections

        sections.layoutManager = LinearLayoutManager(requireContext())
        sections.adapter = ConcatAdapter(headerAdapter, sectionAdapter)
        sections.itemAnimator = null
        nav.layoutManager = LinearLayoutManager(requireContext(), RecyclerView.HORIZONTAL, false)
        nav.adapter = navAdapter
        nav.itemAnimator = null
        listOf<View>(search, login, history, favorites, settings, retry).forEach { control ->
            control.installTvFocusAnimation()
        }
        retry.setOnClickListener { viewModel.refresh() }
        search.setOnClickListener { (requireActivity() as NativeShellActivity).openSearch() }
        // 顶部工具条恢复后，登录入口随登录态切换文案：
        // 未登录「登录」→ 弹扫码层；已登录显示「我的」→ 进设置抽屉（账号/退出都在里面）
        fun refreshLoginEntry() {
            val loggedIn = ServiceLocator.isLoggedIn
            login.text = if (loggedIn) "我的" else "登录"
        }
        refreshLoginEntry()
        login.setOnClickListener {
            if (ServiceLocator.isLoggedIn) openSettings() else
                (requireActivity() as NativeShellActivity).openLogin()
        }
        history.setOnClickListener { (requireActivity() as NativeShellActivity).openHistory() }
        favorites.setOnClickListener { (requireActivity() as NativeShellActivity).openFavorites() }
        settings.setOnClickListener { (requireActivity() as NativeShellActivity).openSettings() }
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
                            navAdapter.submitList(navItems)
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
                                    // 扁平后的海报 mid 序列即「稳定标识列表」；恢复在本提交回调内执行
                                    val mids = items.flatMap { pair ->
                                        buildList {
                                            add(pair.left)
                                            pair.right?.let { add(it) }
                                        }.flatMap { panel -> panel.items.map { it.mid } }
                                    }
                                    val outcome = focusRestorer.restore(
                                        stableIds = mids,
                                        scroll = { pos, off ->
                                            (sections.layoutManager as LinearLayoutManager)
                                                .scrollToPositionWithOffset(pos, off)
                                        },
                                        focus = { pos ->
                                            sectionAdapter.requestPosterFocus(
                                                sections,
                                                mids[pos],
                                                headerAdapter.itemCount,
                                            )
                                        },
                                    )
                                    if (outcome == null || !outcome.focusGranted) {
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
        val rv = sectionsRef
        val focusedView = view?.findFocus()
        val mid = focusedView?.tag as? Long
        if (rv != null && mid != null) {
            val lm = rv.layoutManager as? LinearLayoutManager
            val anchorView = focusedView ?: lm?.findViewByPosition(lm.findFirstVisibleItemPosition())
            val pos = if (anchorView != null) lm?.getPosition(anchorView) ?: -1 else -1
            val anchorId = (anchorView?.tag as? Long) ?: mid
            val offset = if (anchorView != null) anchorView.top - rv.paddingTop else 0
            focusRestorer.record(position = pos.takeIf { it >= 0 }, stableId = anchorId, offset = offset)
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
            HomeNavTarget.CATEGORY -> openCategory(item.id)
            HomeNavTarget.HOT_BOARD -> (requireActivity() as NativeShellActivity).openHotBoard()
        }
    }

    private fun openCategory(pid: Long) {
        (requireActivity() as NativeShellActivity).openCategory(pid)
    }

    /** 金刚区「直播」卡：直进原生直播播放器（不进列表页）。 */
    private fun openLive() {
        (requireActivity() as NativeShellActivity).openLive()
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
        // 登录态可能在本页之外改变（登录弹层返回 / 退出登录），提交头部时顺带刷新顶栏入口
        view?.findViewById<android.widget.Button>(R.id.home_login)?.let { b ->
            b.text = if (ServiceLocator.isLoggedIn) "我的" else "登录"
        }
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
