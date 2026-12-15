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
import com.jerocine.tv.NativeShellActivity
import com.jerocine.tv.R
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.vm.CategoryLibraryViewModel
import com.jerocine.shell.vm.InfinitePages
import com.jerocine.shell.vm.LoadingPresenter
import com.jerocine.shell.focus.FocusRestorer
import com.jerocine.shell.vm.UiState
import com.jerocine.shell.vm.categoryFilterGroups
import kotlinx.coroutines.launch

class CategoryLibraryFragment : Fragment(R.layout.fragment_category_library),
    com.jerocine.tv.NativeShellActivity.TvRefreshable {
    private val viewModel: CategoryLibraryViewModel by viewModels()
    private val pid by lazy { requireArguments().getLong(ARG_PID) }
    private val categoryName by lazy { requireArguments().getString(ARG_NAME).orEmpty().ifBlank { "分类" } }
    private val sort by lazy { requireArguments().getString(ARG_SORT).orEmpty() }
    /** 焦点锚点（本页此前没有任何锚点记录，M6 Task 30 第二轮新增） */
    private val focusRestorer = FocusRestorer()
    // 统一用 JcFilmCard 组件（带榜位/评分/集数三处角标），4 列按可用宽反算，不再用固定宽的另一个卡片布局
    private val posterAdapter = FilmCardAdapter(::openDetail, spanCount = 4)

    /** 是否已展示过内容：首次加载走骨架，之后切筛选保留旧列表以免焦点被清空 */
    private var revealedOnce = false
    private val filterAdapter = CategoryFilterAdapter(::selectFilter)



    /** 设置抽屉「刷新」入口：清缓存后由宿主调用（见 NativeShellActivity.onRefreshPage） */
    override fun refreshData() {
        viewModel.load(pid, sort)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val back = view.findViewById<ImageButton>(R.id.category_library_back)
        val title = view.findViewById<TextView>(R.id.category_library_title)
        val subtitle = view.findViewById<TextView>(R.id.category_library_subtitle)
        val count = view.findViewById<TextView>(R.id.category_library_count)
        val filters = view.findViewById<RecyclerView>(R.id.category_library_filters)
        val list = view.findViewById<RecyclerView>(R.id.category_library_list)
        val footer = view.findViewById<TextView>(R.id.category_library_footer)
        val progress = view.findViewById<ProgressBar>(R.id.category_library_progress)
        val skeleton = view.findViewById<SkeletonView>(R.id.category_library_skeleton)
        val message = view.findViewById<TextView>(R.id.category_library_message)
        val retry = view.findViewById<Button>(R.id.category_library_retry)
        var contentRevealed = false
        var lastHasNext = true

        title.text = categoryName
        subtitle.text = "| ${categoryName}库"
        // 左栏筛选：**单列表**（组标题跨满整行 + chip 各占 1 列，2026-12-15 去掉嵌套列表）。
        // 嵌套列表会各自形成独立焦点域，D-pad 在组末 ↓ 处走不出去 —— 那是
        // 「只能切一个筛选组」「排序组看不到」的真因，不要再套回去。
        filters.layoutManager = BoundaryGridLayoutManager(requireContext(), FILTER_COLUMNS).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int =
                    if (filterAdapter.getItemViewType(position) == CategoryFilterAdapter.TYPE_TITLE) {
                        FILTER_COLUMNS
                    } else {
                        1
                    }
            }
        }
        // chip 间距统一走装饰器（项间 8dp）。**uniformCells=true**：末列也留 gap，
        // 这样 4 颗胶囊同宽同距，不会出现"最后一颗宽出 8dp"（用户 2026-12-15 反馈）。
        filters.addItemDecoration(
            GridGapDecoration(
                resources.getDimensionPixelSize(R.dimen.jc_space_2),
                uniformCells = true,
            ),
        )
        filters.adapter = filterAdapter
        filters.itemAnimator = null
        list.layoutManager = BoundaryGridLayoutManager(requireContext(), RESULT_COLUMN_COUNT)
        list.adapter = posterAdapter
        list.itemAnimator = null
        back.installTvFocusAnimation()
        retry.installTvFocusAnimation()
        back.setOnClickListener { requireActivity().onBackPressedDispatcher.onBackPressed() }
        retry.setOnClickListener { viewModel.load(pid, sort) }
        // 下拉加载：滚到底部自动续页（本页没有分页按钮）
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0) return
                val last = (rv.layoutManager as GridLayoutManager).findLastVisibleItemPosition()
                if (InfinitePages.shouldLoadMore(last, posterAdapter.itemCount, viewModel.canLoadMore(), false)) {
                    viewModel.loadMore()
                }
            }
        })

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    when (state) {
                        UiState.Loading -> {
                            // 骨架替代转圈（位来自 LoadingPresenter，不在此另写判断）
                            val loadingRender = LoadingPresenter.present(true)
                            skeleton.setMode(SkeletonView.Mode.CATALOG)
                            // 切筛选时保留旧列表与左栏（2026-12-14）：否则 list/filters 一起 GONE，
                            // 焦点被清空，回来后系统随手塞给返回按钮 —— 用户说的「焦点抖动丢失」。
                            // 首次加载仍走骨架（此时本来没有内容可保）。
                            skeleton.isVisible = loadingRender.skeletonVisible && !revealedOnce
                            // 重新获取（切筛选/重载）时列表保留旧内容，用居中转圈表示"在取数据"；
                            // 首次进入仍用骨架，不叠转圈（LoadingPresenter：骨架替代转圈，不叠加）
                            progress.isVisible = revealedOnce
                            list.isVisible = revealedOnce
                            filters.isVisible = revealedOnce
                            message.isVisible = false
                            retry.isVisible = false
                        }
                        is UiState.Error -> {
                            // 骨架必须显式关：Loading 分支把它打开了，只关 progress 会让
                            // 灰色占位卡一直盖在错误提示上（用户反馈「占位卡片背景没有隐藏」）
                            skeleton.isVisible = LoadingPresenter.present(false).skeletonVisible
                            progress.isVisible = false
                            list.isVisible = false
                            filters.isVisible = false
                            message.text = "加载失败：${state.message}"
                            message.isVisible = true
                            retry.isVisible = true
                        }
                        is UiState.Success -> {
                            val cards = state.data.films
                            val page = state.data.page
                            // 骨架屏必须显式关掉：Loading 分支把它打开了，
                            // 只关 progress 会让灰卡一直盖在内容上（用户实测反馈）
                            skeleton.isVisible = LoadingPresenter.present(false).skeletonVisible
                            progress.isVisible = false
                            count.text = if (page.total > 0) "共 ${page.total} 部影片" else ""
                            val groups = categoryFilterGroups(state.data)
                            filterAdapter.submitGroups(groups)
                            filters.isVisible = groups.isNotEmpty()
                            posterAdapter.submitList(cards) {
                                if (!contentRevealed && cards.isNotEmpty()) {
                                    contentRevealed = true
                                    list.revealTvContent()
                                }
                                // 焦点恢复必须在本提交回调内执行（此时 item 数与 ViewHolder 才一致）
                                focusRestorer.restore(
                                    stableIds = cards.map { it.mid },
                                    scroll = { pos, off -> (list.layoutManager as androidx.recyclerview.widget.GridLayoutManager).scrollToPositionWithOffset(pos, off) },
                                    focus = { pos ->
                                        list.findViewHolderForAdapterPosition(pos)
                                            ?.itemView?.requestFocus() == true
                                    },
                                )
                            }
                            revealedOnce = true
                            list.isVisible = cards.isNotEmpty()
                            val hasMore = if (page.pageCount > 0) {
                                page.current.toLong() < page.pageCount
                            } else {
                                page.size > 0 && cards.size >= page.size
                            }
                            lastHasNext = hasMore
                            footer.text = if (cards.isNotEmpty()) InfinitePages.footerText(hasMore, false) else ""
                            footer.isVisible = footer.text.isNotEmpty()
                            message.text = if (cards.isEmpty()) "该分类暂无影片" else ""
                            message.isVisible = cards.isEmpty()
                            retry.isVisible = cards.isEmpty()
                        }
                    }
                }
            }
        }
        viewModel.load(pid, sort)

        // 底部「加载中…」/「没有更多了」——随下拉加载状态更新（本页没有分页按钮）
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.loadingMore.collect { loading ->
                    footer.text = InfinitePages.footerText(lastHasNext, loading)
                    footer.isVisible = footer.text.isNotEmpty()
                }
            }
        }
    }

    override fun onDestroyView() {
        val mid = view?.findFocus()?.tag as? Long
        if (mid != null) focusRestorer.record(position = null, stableId = mid)
        super.onDestroyView()
    }

    private fun openDetail(mid: Long) {
        focusRestorer.record(position = null, stableId = mid)
        (requireActivity() as NativeShellActivity).openDetail(mid)
    }

    private fun selectFilter(key: String, value: String) = viewModel.selectFilter(key, value)

    companion object {
        private const val ARG_PID = "pid"
        private const val ARG_NAME = "name"
        private const val ARG_SORT = "sort"
        private const val RESULT_COLUMN_COUNT = 4

        fun newInstance(pid: Long, categoryName: String, sort: String) =
            CategoryLibraryFragment().apply {
                arguments = bundleOf(ARG_PID to pid, ARG_NAME to categoryName, ARG_SORT to sort)
            }
    }
}
