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
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.shell.vm.HotBoardPage
import com.jerocine.shell.vm.HotBoardViewModel
import com.jerocine.shell.vm.InfinitePages
import com.jerocine.shell.vm.UiState
import com.jerocine.tv.NativeShellActivity
import com.jerocine.tv.R
import kotlinx.coroutines.launch

/**
 * 热榜页（M6 Task 35 第三轮）。
 *
 * 本轮最小可用版：默认「全部榜单 + 热度」，网格 / 翻页 / 计数行齐全；
 * **六组筛选区尚未接**（入待补），所以本页暂不接受榜单参数——`board` 恒为 null，
 * sort 由 `HotBoardQuery.sortOrDefault` 产出，UI **只读不写**。
 * 状态只走 `HotBoardPage.render`；焦点全部静态 `nextFocus*`。
 */
class HotBoardFragment : Fragment(R.layout.fragment_hot_board) {

    private val viewModel: HotBoardViewModel by viewModels()
    private val board by lazy { requireArguments().getString(ARG_BOARD) }
    private val posterAdapter = FilmCardAdapter(::openDetail, spanCount = COLUMNS)
    private var currentPageIndex = 1

    /** 列表底部的「加载中 / 没有更多了」（最后一项，随滚动到底才出现） */
    private val footerAdapter = FooterAdapter()

    /** 只抢一次初始焦点（翻页/刷新不再抢，避免把用户移动过的焦点拽回第一项） */
    private val initialFocus = com.jerocine.shell.focus.InitialContentFocus.Claim()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // 顶部导航栏（与首页同一条）：替换原来的「返回按钮 + 标题」，统计不再显示
        // 嵌入首页内容区时不建自己的导航栏（导航由首页统一持有），并去掉顶部大留白
        if (arguments?.getBoolean(ARG_EMBEDDED) == true) {
            view.findViewById<com.jerocine.tv.ui.view.JcTopBar>(R.id.hot_board_top_bar).isVisible = false
        } else {
            com.jerocine.tv.ui.view.PageTopNav(
                viewLifecycleOwner,
                view.findViewById(R.id.hot_board_top_bar),
                onHome = { (requireActivity() as NativeShellActivity).openHome() },
                onCategory = { pid -> (requireActivity() as NativeShellActivity).openCategory(pid) },
                onHotBoard = { /* 已经在热榜页：不重复压栈 */ },
            ).bind(currentCategoryId = null, currentCategoryName = null, hotBoard = true)
        }
        val progress = view.findViewById<ProgressBar>(R.id.hot_board_progress)
        val message = view.findViewById<TextView>(R.id.hot_board_message)
        val grid = view.findViewById<RecyclerView>(R.id.hot_board_grid)
        var lastHasNext = true

        // 一行 6 个（2026-12-13 用户要求，与演员页对齐）
        // footer 作为列表最后一项（用户：「没有更多了」应在滚动区底部，不固定在页面底部），
        // 且它必须占满整行，否则会作为第 7 格挤在最后一行右侧。
        grid.layoutManager = GridLayoutManager(requireContext(), COLUMNS).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int =
                    if (position >= posterAdapter.itemCount) COLUMNS else 1
            }
        }
        grid.adapter = ConcatAdapter(posterAdapter, footerAdapter)
        grid.itemAnimator = null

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
                    footerAdapter.submitList(listOf(FooterAdapter.Text(InfinitePages.footerText(lastHasNext, loading))))
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    when (state) {
                        UiState.Loading -> {
                            progress.isVisible = true
                            grid.isVisible = false
                            message.isVisible = false
                        }
                        is UiState.Error -> {
                            progress.isVisible = false
                            grid.isVisible = false
                            message.text = state.message
                            message.isVisible = true
                        }
                        is UiState.Success -> {
                            val page: HotBoardPage = state.data
                            progress.isVisible = false
                            grid.isVisible = page.render.listVisible
                            message.text = page.render.message
                            message.isVisible = page.render.messageVisible
                            posterAdapter.submitList(page.items)
                            // 首次有数据时把焦点交给内容（用户：进入页面不该先停在返回按钮上）
                            // 嵌入首页内容区时不抢焦点（焦点留在导航条上，可连续切 Tab）
                            if (!arguments?.getBoolean(ARG_EMBEDDED).let { it == true } &&
                                initialFocus.claim(page.items.isNotEmpty())
                            ) {
                                grid.post { grid.requestFocus() }
                            }
                            lastHasNext = page.hasNext
                            // 计数行：服务端真给了总数才显示「共 N 部」，拿不到不编造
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

    private fun load(page: Int) {
        if (page < 1) return
        currentPageIndex = page
        // 翻页与（将来的）筛选变化都走这里；筛选变化时调用方必须传 page = 1
        viewModel.load(board = board, page = page)
    }

    private fun openDetail(mid: Long) {
        (requireActivity() as NativeShellActivity).openDetail(mid)
    }

    companion object {
        /** 一行 6 个（与演员页一致）；adapter 的列宽推导必须用同一个值，否则卡片宽度会算错 */
        private const val COLUMNS = 6
        private const val ARG_BOARD = "board"

        fun newInstance(board: String? = null, embedded: Boolean = false) = HotBoardFragment().apply {
            arguments = bundleOf(ARG_BOARD to board, ARG_EMBEDDED to embedded)
        }

        /** true = 作为首页内容区的 Tab 嵌入（不自建导航栏） */
        private const val ARG_EMBEDDED = "embedded"
    }
}
