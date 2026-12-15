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

class HomeFragment : Fragment(R.layout.fragment_home),
    com.jerocine.tv.NativeShellActivity.TvRefreshable {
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

    /** 导航 A 方案：内容区宿主（分类 / 热榜 Tab）。null = 内容区未创建 */
    private var tabHost: android.widget.FrameLayout? = null

    /** 当前 Tab 的 tag；null = 正在显示「首页」看板 */
    private var tabTag: String? = null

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



    /** 设置抽屉「刷新」入口：清缓存后由宿主调用（见 NativeShellActivity.onRefreshPage） */
    override fun refreshData() {
        // 在 Tab（分类/热榜）上点刷新时，要刷的是 **Tab 里的内容**，不是背后的看板
        // （2026-12-14 审查修正：原先无条件刷看板，用户在分类 Tab 上刷新会看不到任何变化）。
        val tag = tabTag
        if (tag != null) {
            val tab = childFragmentManager.findFragmentByTag(tag)
            if (tab is NativeShellActivity.TvRefreshable) {
                tab.refreshData()
                return
            }
        }
        // 手动刷新同时重拉「近期历史」：登录/退出后它的数据源换了（本地 ↔ 云端）
        loadRecentOnce(force = true)
        viewModel.refresh()
    }

    /** 账号态变化（登录成功 / 退出登录）后立即重拉近期历史，不必退出应用 */
    fun reloadRecentForAccountChange() {
        loadRecentOnce(force = true)
    }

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
        // 内容区宿主：导航 Tab 的容器（首页看板与 Tab 内容只切 visibility，不重建）
        val host = view.findViewById<android.widget.FrameLayout>(R.id.home_tab_host)
        tabHost = host

        // 返回键**不在这里注册**：改用 Activity 已有的返回回调统一处理
        // （见 NativeShellActivity 里 `homeFragment?.isOnTab()` 分支）。
        // 原因：Fragment 上用 viewLifecycleOwner 注册的回调在本机（API 23）实测不生效，
        // 返回被 Activity 的退出闸门吃掉，既不回首页也不退出。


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
            // **头部（hero + 近期历史 + 金刚区）只记"区域"，不记具体影片**（2026-12-15 用户第 5 条）：
            // hero 是自动轮播的，记下"当时是哪一部"几秒后必然失效；一旦失效就会去别行找同片，
            // 于是焦点乱跳。记成"第 0 项 + 无标识"，恢复时只把焦点交回头部区域。
            if (located.first == HEADER_ITEM_POSITION) {
                focusRestorer.record(HEADER_ITEM_POSITION, null, located.second)
            } else {
                focusRestorer.record(located.first, mid, located.second)
            }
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
                                        // 首屏内容真的画出来了 → 外壳收起品牌启动画面
                                        // （2026-12-15 用户第 1 条：无缓存首屏的骨架占位不好看）
                                        (requireActivity() as? NativeShellActivity)
                                            ?.dismissBrandSplash()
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
                                        // 已经恢复过：位置不动。但**数据可能来第二次**
                                        // （落盘快照 → 网络），第二次 submitList 会重建头部
                                        // ViewHolder，焦点会丢 → 系统乱挑（这也是「焦点随机」的来源）。
                                        // 只在「焦点完全没了」时补一次，且延后一帧确认
                                        // （commit 回调里 layout 未必完成，立即查会误判）。
                                        val focusedMid = focusRestorer.anchor?.stableId
                                        val headerAnchor = focusedMid == null &&
                                            focusRestorer.anchor?.position == HEADER_ITEM_POSITION
                                        if (hasPosters && (focusedMid != null || headerAnchor)) {
                                            sections.post {
                                                if (sections.findFocus() == null) {
                                                    val back = focusedMid != null &&
                                                        sectionAdapter.requestPosterFocus(
                                                            sections, focusedMid, headerAdapter.itemCount, 0,
                                                            preferredRow = anchor?.position,
                                                        )
                                                    if (!back) headerAdapter.requestInitialFocus(sections)
                                                }
                                            }
                                        }
                                    } else if (anchorPos >= 0) {
                                        scrollAnchorApplied = true
                                        val lm = sections.layoutManager as LinearLayoutManager
                                        // 位置可能因头部变化而越界，夹到合法范围
                                        val target = anchorPos.coerceIn(0, items.size.coerceAtLeast(1))
                                        // 焦点：优先按**离开时那张卡的 mid**回到它（requestPosterFocus 自己
                                        // 会按 mid 反查所在行并滚动，不需要我们用下标去猜）。
                                        // mid 为空（离开时焦点在 hero/金刚区/导航上）时只恢复滚动位置。
                                        val focusedMid = anchor?.stableId
                                        if (focusedMid == null && anchor?.position == HEADER_ITEM_POSITION) {
                                            // 离开时焦点在**头部区域**（hero / 近期历史 / 金刚区）：
                                            // 只把焦点交回头部，不去猜"当时是哪一部片"（hero 会轮播，猜必错）
                                            lm.scrollToPositionWithOffset(HEADER_ITEM_POSITION, scrollAnchorOffset)
                                            headerAdapter.requestInitialFocus(sections)
                                        } else {
                                            val restored = focusedMid != null && hasPosters &&
                                                sectionAdapter.requestPosterFocus(
                                                    sections, focusedMid, headerAdapter.itemCount,
                                                    scrollAnchorOffset,
                                                    // **只在离开时那一行里找**；找不到就回页面顶部，
                                                    // 绝不去别行搜同一部片（用户第 5 条）
                                                    preferredRow = anchor?.position,
                                                )
                                            if (!restored) {
                                                // 兜底 = **回页面顶部**（用户明确："不行就回页面顶部"）
                                                lm.scrollToPositionWithOffset(0, 0)
                                                headerAdapter.requestInitialFocus(sections)
                                            }
                                        }
                                    } else {
                                        scrollAnchorApplied = true
                                        (sections.layoutManager as LinearLayoutManager)
                                            .scrollToPositionWithOffset(0, 0)
                                        // 首次进入（新开一次应用 / 锚点已清）：**直接聚焦顶部导航的「首页」**。
                                        //
                                        // 为什么不再去抢「第一张历史卡」（2026-12-14 用户拍板
                                        // 「甚至为了稳妥你可以直接聚焦在首页都行」）：
                                        // 卡片焦点依赖「数据到达 + header 绑定 + 嵌套水平列表 layout」三件事，
                                        // 冷启动时这三件事的先后顺序不确定，抢早了就落空，落空后系统会
                                        // **自己随便挑**一个可聚焦元素（真机挑到过顶栏的「电影片」）——
                                        // 表现就是「焦点随机」。导航第一项位置固定、永远可聚焦，
                                        // 不存在这种竞态，从它按 ↓ 再进内容区也是自然的阅读顺序。
                                        navAdapter.select(0)
                                        focusNav()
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
        val focusedInHeader = focused != null && rv != null &&
            ListFocusAnchor.locate(rv, focused)?.first == HEADER_ITEM_POSITION
        if (rv != null && focused != null && focusedInHeader) {
            // 头部区域（hero / 近期历史 / 金刚区）：只记区域，不记具体影片
            focusRestorer.record(HEADER_ITEM_POSITION, null, 0)
        } else if (rv != null && focused != null && mid != null) {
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
    /**
     * 导航点击 → **切换内容区**，不换页面（2026-12-14 导航 A 方案）。
     *
     * 原来每点一次导航就 `replace()` 掉整个首页，于是：焦点丢失、不能连续切、
     * 返回时一路退回到「上一个分类页」。现在导航条是首页的一部分、内容只换右边，
     * 焦点始终留在导航上，可以连续按左右切；返回键由 [backToHomeTab] 处理。
     */
    private fun openNav(item: HomeNavItem) {
        when (item.target) {
            HomeNavTarget.HOME -> backToHomeTab()
            HomeNavTarget.CATEGORY -> switchToCategory(item.id)
            HomeNavTarget.HOT_BOARD -> switchToHotBoard()
        }
        selectNav(item.target, if (item.target == HomeNavTarget.CATEGORY) item.id else null)
    }

    /** 回到「首页」看板：内容区隐藏、看板显示（两者都只切 visibility，状态原样保留） */
    fun backToHomeTab() {
        tabTag = null
        tabHost?.isVisible = false
        sectionsRef?.isVisible = true
        selectNav(HomeNavTarget.HOME, null)
        // 焦点交回导航条：用户可以接着按左右继续切，不用先按回内容区
        focusNav()
    }

    fun switchToCategory(pid: Long) {
        showTab("cat:$pid") { CategoryFragment.newInstance(pid) }
        selectNav(HomeNavTarget.CATEGORY, pid)
    }

    fun switchToHotBoard() {
        showTab("hot") { HotBoardFragment.newInstance() }
        selectNav(HomeNavTarget.HOT_BOARD, null)
    }

    /**
     * 显示某个 Tab 的内容。
     *
     * - 已创建过 → `show`（视图状态、滚动、焦点都还在）
     * - 首次进入 → `add`（懒加载：没点过的 Tab 不请求数据）
     * - 其余 Tab → `hide`（不销毁，切回来不用重新加载）
     *
     * 用 `commitNowAllowingStateLoss`：导航的高亮与内容显隐必须同一帧生效，
     * 否则会出现「高亮已切、内容还是旧的」这种一帧错位。
     */
    private fun showTab(tag: String, factory: () -> Fragment) {
        val host = tabHost ?: return
        if (tag != tabTag) {
            val fm = childFragmentManager
            val tx = fm.beginTransaction().setReorderingAllowed(true)
            fm.fragments.forEach { existing -> if (existing.tag != tag) tx.hide(existing) }
            val existed = fm.findFragmentByTag(tag)
            if (existed == null) tx.add(R.id.home_tab_host, factory(), tag) else tx.show(existed)
            tx.commitNowAllowingStateLoss()
            tabTag = tag
        }
        host.isVisible = true
        sectionsRef?.isVisible = false
    }

    /** 内容区是否停在某个 Tab（分类/热榜）上；返回键据此先回「首页」看板 */
    fun isOnTab(): Boolean = tabTag != null

    /**
     * 把焦点交回顶部导航条（返回首页后用户可以继续按左右切 Tab）。
     *
     * 先请导航容器自己接焦点（D-pad 左右切项靠它）；
     * 容器接不住（不可聚焦/子项才可聚焦）就退到**当前选中项/首个可聚焦子项**，
     * 否则会留下"焦点既不在容器、也不在任何导航项"的中间态。
     */
    private fun focusNav() {
        val nav = view?.findViewById<JcTopBar>(R.id.home_top_bar)?.navigation ?: return
        // **聚焦当前选中的那一项**（用户 2026-12-15 第 1 条：返回后要回到"当前标签项"，
        // 而不是永远落在「首页」上）。
        //
        // 不能只 `nav.requestFocus()`：RecyclerView 拿到焦点后，系统默认把焦点交给
        // **第一个可聚焦子项**（= 首页），与"当前标签"无关 —— 真机现象就是这个。
        if (focusNavItem(nav, navAdapter.selectedPosition())) return
        nav.requestFocus()
        if (nav.hasFocus() || nav.findFocus() != null) return
        for (i in 0 until nav.childCount) {
            if (nav.getChildAt(i).requestFocus()) return
        }
    }

    /**
     * 焦点当前是否落在**顶栏导航**里。
     *
     * 用 `navigation.findFocus()`：有后代持有焦点时它返回那个视图，否则 null。
     * 注意首页被 hide 时整棵子树都拿不到焦点 → 返回 false，
     * 所以调用方必须**先判返回栈**（二级页由 popBackStack 优先消费返回键）。
     */
    fun isFocusInNav(): Boolean =
        holdsFocus(view?.findViewById<JcTopBar>(R.id.home_top_bar)?.navigation)

    /**
     * 返回阶梯的第一级（2026-12-15 用户定的行为，比上一版多一步「先滚到顶」）：
     * 「分类页 / 热榜页在焦点非导航栏时，按返回**先把页面拉到最上方**，
     *  然后聚焦到导航栏当前的标签项，再次按则回到首页」。
     *
     * 滚动放在这里而不是各页面里，是因为"回到顶部"对首页看板与各 Tab 是同一件事，
     * 由承载导航的首页统一做，Tab 只提供自己的滚动容器。
     *
     * @return true = 处理了这一次返回（焦点原本不在导航栏）；false = 焦点本来就在导航栏
     */
    fun scrollTopAndFocusNav(): Boolean {
        if (isFocusInNav()) return false
        scrollContentToTop()
        focusNav()
        return true
    }

    /** 内容区（首页看板 / 当前 Tab）滚到最上方；hack：Tab 的内容由各自 Fragment 自己滚 */
    private fun scrollContentToTop() {
        val tag = tabTag
        if (tag == null) {
            sectionsRef?.scrollToPosition(0)
            return
        }
        val fm = childFragmentManager
        val current = fm.findFragmentByTag(tag) ?: return
        when (current) {
            is CategoryFragment -> current.scrollContentToTop()
            is HotBoardFragment -> current.scrollContentToTop()
        }
    }

    /** 导航高亮跟随当前内容（用户 2026-12-13：选中项要高亮加深） */
    private fun selectNav(target: HomeNavTarget, id: Long?) {
        val pos = navAdapter.currentList.indexOfFirst {
            it.target == target && (id == null || it.id == id)
        }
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

    /**
     * 拉「近期历史」三张卡。
     *
     * @param force 登录/退出登录后必须强制重拉（2026-12-15 用户第 7 条：
     *        登录成功后「近期历史」还是匿名时的内容，要退出应用重进才刷新）。
     *        匿名态读本地历史、登录态读云端历史，账号一变**数据源就换了**，
     *        所以不能沿用"只加载一次"的缓存。
     */
    private fun loadRecentOnce(force: Boolean = false) {
        if (recentLoaded && !force) return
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

        /**
         * 首页列表第 0 项 = 头部（hero 轮播 + 近期历史 + 金刚区）。
         * 锚点落在这一项时只记「区域」，不记具体影片（2026-12-15 用户第 5 条：
         * hero 会轮播，记"当时是哪一部"几秒后必然失效）。
         */
        const val HEADER_ITEM_POSITION = 0
    }
}
