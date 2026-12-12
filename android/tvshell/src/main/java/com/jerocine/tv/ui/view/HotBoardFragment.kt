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
    private val posterAdapter = PosterAdapter(::openDetail, R.layout.item_poster, spanCount = 4)
    private var currentPageIndex = 1

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<TextView>(R.id.hot_board_title).text =
            "热榜 · " + (board?.ifBlank { null } ?: "全部榜单")
        val progress = view.findViewById<ProgressBar>(R.id.hot_board_progress)
        val count = view.findViewById<TextView>(R.id.hot_board_count)
        val message = view.findViewById<TextView>(R.id.hot_board_message)
        val footer = view.findViewById<TextView>(R.id.hot_board_footer)
        val grid = view.findViewById<RecyclerView>(R.id.hot_board_grid)
        var lastHasNext = true

        grid.layoutManager = GridLayoutManager(requireContext(), 4)
        grid.adapter = posterAdapter
        grid.itemAnimator = null

        view.findViewById<ImageButton>(R.id.hot_board_back).setOnClickListener {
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
                    footer.text = InfinitePages.footerText(lastHasNext, loading)
                    footer.isVisible = footer.text.isNotEmpty()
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
                            lastHasNext = page.hasNext
                            // 计数行：服务端真给了总数才显示「共 N 部」，拿不到不编造
                            count.text = if (page.total > 0) "共 " + page.total + " 部影片" else ""
                            footer.text = if (page.items.isNotEmpty()) InfinitePages.footerText(page.hasNext, false) else ""
                            footer.isVisible = footer.text.isNotEmpty()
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
        private const val ARG_BOARD = "board"

        fun newInstance(board: String? = null) = HotBoardFragment().apply {
            arguments = bundleOf(ARG_BOARD to board)
        }
    }
}
