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
class ActorFragment : Fragment(R.layout.fragment_actor) {

    private val viewModel: ActorViewModel by viewModels()
    private val actorName by lazy { requireArguments().getString(ARG_NAME).orEmpty() }
    private val posterAdapter = PosterAdapter(::openDetail, R.layout.item_poster, spanCount = 4)
    private var selectedYear: Int? = null
    private var selectedPid: Long? = null
    private var currentPage = 1

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<TextView>(R.id.actor_title).text = "$actorName · 参演影片"
        val progress = view.findViewById<ProgressBar>(R.id.actor_progress)
        val message = view.findViewById<TextView>(R.id.actor_message)
        val footer = view.findViewById<TextView>(R.id.actor_footer)
        val filters = view.findViewById<View>(R.id.actor_filters)
        val yearList = view.findViewById<RecyclerView>(R.id.actor_year_list)
        val categoryList = view.findViewById<RecyclerView>(R.id.actor_category_list)
        val grid = view.findViewById<RecyclerView>(R.id.actor_grid)
        var lastHasNext = true

        grid.layoutManager = GridLayoutManager(requireContext(), 4)
        grid.adapter = posterAdapter
        grid.itemAnimator = null
        yearList.layoutManager = LinearLayoutManager(requireContext(), RecyclerView.HORIZONTAL, false)
        categoryList.layoutManager = LinearLayoutManager(requireContext(), RecyclerView.HORIZONTAL, false)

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
                    footer.text = InfinitePages.footerText(lastHasNext, loading)
                    footer.isVisible = footer.text.isNotEmpty()
                }
            }
        }

        // facets 只取一次（ViewModel 内保证），空则整个筛选区隐藏
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.facets.collect { facets ->
                    val hasYears = facets?.years?.isNotEmpty() == true
                    val hasCategories = facets?.categories?.isNotEmpty() == true
                    filters.isVisible = hasYears || hasCategories
                    yearList.isVisible = hasYears
                    categoryList.isVisible = hasCategories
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
                            val page = state.data
                            progress.isVisible = false
                            grid.isVisible = page.render.listVisible
                            message.text = page.render.message
                            message.isVisible = page.render.messageVisible
                            posterAdapter.submitList(page.items)
                            lastHasNext = page.hasNext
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
        currentPage = page
        viewModel.load(actorName, yearFrom = selectedYear, pid = selectedPid, page = page)
    }

    private fun openDetail(mid: Long) {
        (requireActivity() as NativeShellActivity).openDetail(mid)
    }

    companion object {
        private const val ARG_NAME = "actor_name"

        fun newInstance(name: String) = ActorFragment().apply {
            arguments = bundleOf(ARG_NAME to name)
        }
    }
}
