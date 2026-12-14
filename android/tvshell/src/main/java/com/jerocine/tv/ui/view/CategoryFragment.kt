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

class CategoryFragment : Fragment(R.layout.fragment_category) {
    private val initialFocus = com.jerocine.shell.focus.InitialContentFocus.Claim()
    private val viewModel: CategoryViewModel by viewModels()
    private val categoryAdapter = CategoryAdapter(::openDetail, ::openLibrary)
    private val pid: Long by lazy { requireArguments().getLong(ARG_PID) }
    private var categoryName = "分类"

    /** 导航栏是否已用真实分类名重绑过（只在第一次成功后绑一次，翻页/刷新不重复请求） */
    private var navRebound = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val list = view.findViewById<RecyclerView>(R.id.category_list)
        val progress = view.findViewById<ProgressBar>(R.id.category_progress)
        val message = view.findViewById<TextView>(R.id.category_message)
        val retry = view.findViewById<Button>(R.id.category_retry)
        var contentRevealed = false
        val layoutManager = GridLayoutManager(requireContext(), COLUMN_COUNT)
        layoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int =
                if (categoryAdapter.getItemViewType(position) == CategoryAdapter.TYPE_HEADER) COLUMN_COUNT else 1
        }
        list.layoutManager = layoutManager
        list.adapter = categoryAdapter
        list.itemAnimator = null
        retry.installTvFocusAnimation()
        retry.setOnClickListener { viewModel.load(pid) }
        // 顶部导航栏与首页同款（2026-12-13）：替换掉原来的「返回 + 标题 + 分类库按钮」行。
        // 返回仍可用系统返回键；点导航里的「首页」直接回首页。
        // 本分类若不在前 4 个里，会自动在最右侧补一项并高亮（见 PageTopNav 注释）。
        val topNav = PageTopNav(
            lifecycleOwner = viewLifecycleOwner,
            topBar = view.findViewById(R.id.category_top_bar),
            onHome = { (requireActivity() as NativeShellActivity).openHome() },
            onCategory = { id -> (requireActivity() as NativeShellActivity).openCategory(id) },
            onHotBoard = { (requireActivity() as NativeShellActivity).openHotBoard() },
        )
        topNav.bind(currentCategoryId = pid, currentCategoryName = categoryName)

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
                            // 标题也已并入顶部导航栏，这里不再更新 TextView。
                            // 但「补一项」需要**真实分类名**，而它要等数据回来才知道 —— 重绑一次。
                            if (!navRebound) {
                                navRebound = true
                                topNav.bind(currentCategoryId = pid, currentCategoryName = categoryName)
                            }
                            progress.isVisible = false
                            categoryAdapter.submitList(rows) {
                                if (!contentRevealed && rows.isNotEmpty()) {
                                    contentRevealed = true
                                    list.revealTvContent()
                                }
                                if (initialFocus.claim(rows.isNotEmpty())) {
                                    list.post { list.requestFocus() }
                                }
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
