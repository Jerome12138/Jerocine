package com.jerocine.tv.ui.view

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.vm.ActorViewModel
import com.jerocine.shell.vm.InfinitePages
import com.jerocine.shell.vm.UiState
import com.jerocine.tv.NativeShellActivity
import com.jerocine.tv.R
import kotlinx.coroutines.launch

/**
 * 演员参演影片页（M6 Task 34 第三轮）。版式照分类库：左/上筛选 + 4 列网格 + 上一页/下一页。
 *
 * 状态只看 [com.jerocine.shell.vm.ActorPage.render]（Task 28 的 ListStatePresenter 口径），
 * 页面内不写第二套状态判断。焦点全部用布局里的静态 `nextFocus*`，不在代码里装动画。
 */
class ActorFragment : Fragment(R.layout.fragment_actor),
    com.jerocine.tv.NativeShellActivity.TvRefreshable {

    private val viewModel: ActorViewModel by viewModels()
    private val actorName by lazy { requireArguments().getString(ARG_NAME).orEmpty() }
    // 演员页 6 列（2026-12-13 用户：影片按一排 6 个展示）。
    // spanCount 必须与下面 GridLayoutManager 的列数一致，否则列宽算错、卡片溢出。
    private val posterAdapter = FilmCardAdapter(::openDetail, spanCount = ACTOR_COLUMNS)
    private var selectedPid: Long? = null
    private var currentPage = 1

    /** pid → 分类名，由列表结果里的 Card(pid, cName) 逐步补全（facets 接口不带名字） */
    private val pidToName = mutableMapOf<Long, String>()

    /** 列表底部的「加载中 / 没有更多了」（列表最后一项，随内容滚到底才出现） */
    private val footerAdapter = FooterAdapter()

    private val initialFocus = com.jerocine.shell.focus.InitialContentFocus.Claim()

    /**
     * 是否已经展示过内容。
     *
     * 用途（2026-12-14 用户：切筛选项时不要刷新返回按钮/标题/筛选组，只刷影片，以免焦点抖动）：
     * 首次加载隐藏列表显示转圈；**之后的筛选/刷新保留列表**，只在顶部显示进度，
     * 这样焦点不会被「列表突然 GONE」清空再被系统随手塞回返回按钮。
     */
    private var revealedOnce = false

    /** 筛选行头部（只保留「类型」一个维度，年份维度按用户要求去掉） */
    private val facetHeaderAdapter = FacetHeaderAdapter { chip ->
        selectedPid = chip.key.toLongOrNull()
        load(1)
    }



    /** 设置抽屉「刷新」入口：清缓存后由宿主调用（见 NativeShellActivity.onRefreshPage） */
    override fun refreshData() {
        currentPage = 1
        load(1)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<TextView>(R.id.actor_title).text = "$actorName · 参演影片"
        val progress = view.findViewById<ProgressBar>(R.id.actor_progress)
        val message = view.findViewById<TextView>(R.id.actor_message)
        val grid = view.findViewById<RecyclerView>(R.id.actor_grid)
        var lastHasNext = true

        grid.layoutManager = BoundaryGridLayoutManager(requireContext(), ACTOR_COLUMNS)
        // footer 作为列表**最后一项**（2026-12-13 用户：「没有更多了」应在滚动区底部，
        // 而不是固定在页面底部）。footerAdapter 占满整行，所以给 spanSize=列数。
        // 三段：筛选行（跨整行）+ 影片网格 + 「加载中/没有更多了」（跨整行）
        grid.adapter = ConcatAdapter(facetHeaderAdapter, posterAdapter, footerAdapter)
        val lm = grid.layoutManager as GridLayoutManager
        lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                val header = facetHeaderAdapter.itemCount
                if (position < header) return ACTOR_COLUMNS
                return if (position >= header + posterAdapter.itemCount) ACTOR_COLUMNS else 1
            }
        }
        grid.itemAnimator = null

        view.findViewById<ImageButton>(R.id.actor_back).setOnClickListener {
            requireActivity().onBackPressedDispatcher.onBackPressed()
        }
        // 下拉加载：滚到底部自动续页（本页没有分页按钮）
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0) return
                val last = (rv.layoutManager as GridLayoutManager).findLastVisibleItemPosition()
                if (InfinitePages.shouldLoadMore(last, posterAdapter.itemCount, viewModel.canLoadMore(), false)) {
                    viewModel.loadMore()
                }
            }
        })
        load(1)

        // 底部「加载中…」/「没有更多了」——随下拉加载状态更新（本页没有分页按钮）
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.loadingMoreState.collect { loading ->
                    footerAdapter.submitList(
                        listOf(FooterAdapter.Text(InfinitePages.footerText(lastHasNext, loading))),
                    )
                }
            }
        }

        // facets 只取一次（ViewModel 内保证），空则整个筛选区隐藏
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.facets.collect {
                    // 只渲染「类型」维度；年份维度已按用户要求去掉。
                    // chips 为空时 submit(empty) → 头部整个不参与列表（不留一条空行）。
                    refreshFacetSelection()
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    when (state) {
                        UiState.Loading -> {
                            // 首次才整列表隐藏；筛选/刷新保留旧内容（否则焦点会丢）
                            // 首次进入用骨架；重新获取保留旧内容并给居中转圈（2026-12-15 用户反馈）
                            progress.isVisible = revealedOnce
                            if (!revealedOnce) grid.isVisible = false
                            message.isVisible = false
                        }
                        is UiState.Error -> {
                            progress.isVisible = false
                            grid.isVisible = false
                            message.text = state.message
                            message.isVisible = true
                        }
                        is UiState.Success -> {
                            val page = state.data
                            progress.isVisible = false
                            grid.isVisible = page.render.listVisible
                            message.text = page.render.message
                            message.isVisible = page.render.messageVisible
                            page.items.forEach { item ->
                                if (item.pid > 0 && item.cName.isNotBlank()) pidToName[item.pid] = item.cName
                            }
                            revealedOnce = true
                            posterAdapter.submitList(page.items)
                            // 分类名补全后刷新 chip 文案（facets 可能比首屏影片先到）
                            refreshFacetSelection()
                            if (initialFocus.claim(page.items.isNotEmpty())) {
                                grid.post { grid.requestFocus() }
                            }
                            lastHasNext = page.hasNext
                            footerAdapter.submitList(
                                listOf(
                                    FooterAdapter.Text(
                                        if (page.items.isNotEmpty()) InfinitePages.footerText(page.hasNext, false) else "",
                                    ),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * 重刷 chip 的选中态（facets 只取一次，选中态是本地状态，点击后不再请求接口）。
     * 不重刷的话点完「2026」再回到列表，chip 上看不出当前选中哪一项。
     */
    private fun refreshFacetSelection() {
        val facets = viewModel.facets.value ?: return
        facetHeaderAdapter.submit(
            listOf(FacetChip(PID_ALL, "全部", selectedPid == null)) +
                facets.categories.map {
                    // 分类后面带影片数量（接口给了 count）：`电影片 (128)`
                    // 数量只作**展示**，不参与判定；为 0 时不显示括号，避免「(0)」噪声
                    val name = categoryLabel(it.pid)
                    val label = if (it.count > 0) "$name (${it.count})" else name
                    FacetChip(it.pid.toString(), label, selectedPid == it.pid)
                },
        )
    }

    /**
     * pid → 分类名。facets 接口只给 pid 和计数、**不给名字**；
     * 名字从列表结果里推导（每张卡片自带 pid + cName），这是真实数据、不是编造。
     * 万一某 pid 在已加载的影片里没出现过，就退回「分类N」——宁缺勿错。
     */
    private fun categoryLabel(pid: Long): String =
        pidToName[pid]?.ifBlank { null } ?: "分类$pid"

    private fun load(page: Int) {
        if (page < 1) return
        currentPage = page
        viewModel.load(actorName, pid = selectedPid, page = page)
    }

    private fun openDetail(mid: Long) {
        (requireActivity() as NativeShellActivity).openDetail(mid)
    }

    companion object {

        /** 演员页网格列数（用户：一排 6 个） */
        private const val ACTOR_COLUMNS = 6

        /** 「全部」chip 的 key：不是合法年份 / 不是合法 pid，所以 toIntOrNull / toLongOrNull 返回 null → 清条件 */
        private const val YEAR_ALL = "all"
        private const val PID_ALL = "all"

        private const val ARG_NAME = "actor_name"

        fun newInstance(name: String) = ActorFragment().apply {
            arguments = bundleOf(ARG_NAME to name)
        }
    }
}
