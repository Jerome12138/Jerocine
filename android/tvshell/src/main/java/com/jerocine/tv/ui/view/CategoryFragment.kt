package com.jerocine.tv.ui.view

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
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.NativeShellActivity
import com.jerocine.tv.R
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.vm.CategoryViewModel
import com.jerocine.shell.vm.UiState
import com.jerocine.shell.vm.deriveCategoryTvSections
import com.jerocine.shell.vm.flattenCategoryRows
import kotlinx.coroutines.launch

class CategoryFragment : Fragment(R.layout.fragment_category),
    com.jerocine.tv.NativeShellActivity.TvRefreshable {
    private val viewModel: CategoryViewModel by viewModels()
    private val categoryAdapter = CategoryAdapter(::openDetail, ::openLibrary)
    private val pid: Long by lazy { requireArguments().getLong(ARG_PID) }
    private var categoryName = "分类"



    /** 设置抽屉「刷新」入口：清缓存后由宿主调用（见 NativeShellActivity.onRefreshPage） */
    override fun refreshData() {
        viewModel.load(pid)
    }

    /** 分类页的内容列表（返回键"先把页面拉到最上方"要用） */
    private var contentList: RecyclerView? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val list = view.findViewById<RecyclerView>(R.id.category_list)
        contentList = list
        val progress = view.findViewById<ProgressBar>(R.id.category_progress)
        val message = view.findViewById<TextView>(R.id.category_message)
        val retry = view.findViewById<Button>(R.id.category_retry)
        var contentRevealed = false
        val layoutManager = BoundaryGridLayoutManager(requireContext(), COLUMN_COUNT)
        layoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int =
                if (categoryAdapter.getItemViewType(position) == CategoryAdapter.TYPE_HEADER) COLUMN_COUNT else 1
        }
        list.layoutManager = layoutManager
        list.adapter = categoryAdapter
        list.itemAnimator = null
        retry.installTvFocusAnimation()
        retry.setOnClickListener { viewModel.load(pid) }
        // 分类页**只作为首页内容区的一个 Tab 存在**（2026-12-14 用户确认：
        // 「分类页面以后都是嵌入页面了吧？需要单独加开关吗？」→ 不需要）。
        //
        // 所以这里没有 embedded 开关，形态是唯一的：
        // - 不自建顶部导航栏（导航由首页统一持有，自带一条会出现两条导航）；
        // - 顶部留白交给宿主 `home_tab_host`（它已按 jc_home_content_top 让出导航条高度）。
        //   之前这里有开关、嵌入时页面又保留一份 12dp，两处各让一次 → 留白比首页多，
        //   正是用户看到的「分类 Tab 留白比首页高」。去掉开关后这种事不可能再发生。
        list.setPadding(list.paddingLeft, 0, list.paddingRight, list.paddingBottom)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    when (state) {
                        UiState.Loading -> {
                            progress.isVisible = true
                            list.isVisible = false
                            message.isVisible = false
                            retry.isVisible = false
                        }
                        is UiState.Error -> {
                            progress.isVisible = false
                            list.isVisible = false
                            message.text = "加载失败：${state.message}"
                            message.isVisible = true
                            retry.isVisible = true
                        }
                        is UiState.Success -> {
                            val rows = flattenCategoryRows(deriveCategoryTvSections(state.data))
                            categoryName = state.data.title?.name?.ifBlank { "分类" } ?: "分类"
                            // 「分类库」按钮已删（用户：它与分组标题右侧的「更多」是同一个页面）。
                            progress.isVisible = false
                            categoryAdapter.submitList(rows) {
                                if (!contentRevealed && rows.isNotEmpty()) {
                                    contentRevealed = true
                                    list.revealTvContent()
                                }
                                // 不抢焦点：焦点要留在导航条上，否则一点 Tab 焦点就被拽进内容，
                                // 「连续切导航」又断了。initialFocus 因此在分类页已无用处，
                                // 保留字段会被 lint 判未使用 —— 一并删掉（见下）。

                            }
                            list.isVisible = rows.isNotEmpty()
                            message.text = if (rows.isEmpty()) "暂无分类内容" else ""
                            message.isVisible = rows.isEmpty()
                            retry.isVisible = rows.isEmpty()
                        }
                    }
                }
            }
        }
        viewModel.load(pid)
    }

    /** 返回键第一级：内容滚到最上方（滚动本身做成幂等，已经在顶就什么都不发生） */
    fun scrollContentToTop() {
        contentList?.scrollToPosition(0)
    }

    private fun openDetail(mid: Long) = (requireActivity() as NativeShellActivity).openDetail(mid)

    private fun openLibrary(sort: String) =
        (requireActivity() as NativeShellActivity).openCategoryLibrary(pid, categoryName, sort)

    companion object {

        private const val ARG_PID = "pid"
        private const val COLUMN_COUNT = 6

        fun newInstance(pid: Long) = CategoryFragment().apply {
            arguments = Bundle().apply { putLong(ARG_PID, pid) }
        }
    }
}
