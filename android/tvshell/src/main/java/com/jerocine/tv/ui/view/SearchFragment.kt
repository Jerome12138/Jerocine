package com.jerocine.tv.ui.view

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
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
import com.jerocine.player.ui.JcUi
import com.jerocine.tv.NativeShellActivity
import com.jerocine.tv.R
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.data.applySearchKeyboardKey
import com.jerocine.shell.vm.SearchViewModel
import com.jerocine.shell.vm.EmptyAction
import com.jerocine.shell.vm.ListStatePresenter
import com.jerocine.shell.vm.LoadingPresenter
import com.jerocine.shell.vm.UiState
import com.jerocine.shell.vm.deriveSearchTvModel
import com.jerocine.shell.vm.searchKeyboardKeys
import kotlinx.coroutines.launch

class SearchFragment : Fragment(R.layout.fragment_search) {
    private val viewModel: SearchViewModel by viewModels()
    private val resultAdapter = FilmCardAdapter(::openDetail, spanCount = 4)

    private var keyword = ""
    private var histories = emptyList<String>()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val query = view.findViewById<TextView>(R.id.search_query)
        val back = view.findViewById<ImageButton>(R.id.search_back)
        val keyboard = view.findViewById<RecyclerView>(R.id.search_keyboard)
        val historyRow = view.findViewById<LinearLayout>(R.id.search_history_row)
        val clearHistory = view.findViewById<Button>(R.id.search_clear_history)
        val results = view.findViewById<RecyclerView>(R.id.search_results)
        val progress = view.findViewById<ProgressBar>(R.id.search_progress)
        val message = view.findViewById<TextView>(R.id.search_message)
        val retry = view.findViewById<Button>(R.id.search_retry)
        val skeleton = view.findViewById<SkeletonView>(R.id.search_skeleton)
        val resultCount = view.findViewById<TextView>(R.id.search_result_count)
        var resultsRevealed = false

        histories = ServiceLocator.tokenStore.searchHistory()
        // 一行 6 个圆角方块（2026-12-14 用户要求，参考图：A-Z/0-9 六列）。
        // 36 个字母数字 = 6 行；功能键退格/空格/清空 各跨 2 格，正好占满一行。
        keyboard.layoutManager = GridLayoutManager(requireContext(), KEY_COLUMNS).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int =
                    if (position < ALNUM_KEY_COUNT) 1 else keySpanAt(position)
            }
        }
        // 键盘键间距走装饰器（原每键 margin 3dp → 相邻 6dp，改后同值且边缘不多留）
        keyboard.addItemDecoration(
            CardGapDecoration(resources.getDimensionPixelSize(R.dimen.jc_tv_key_gap)),
        )
        // 输入即搜（2026-12-14）：**没有单独的「搜索」键** —— 每敲一个字母/功能键都立即刷新结果。
        keyboard.adapter = SearchKeyboardAdapter(searchKeyboardKeys()) { key ->
            val command = when (key) {
                "退格" -> "BACKSPACE"
                "空格" -> "SPACE"
                "清空" -> "CLEAR"
                else -> key
            }
            keyword = applySearchKeyboardKey(keyword, command)
            query.text = keyword.ifBlank { "输入关键字 / 拼音首字母" }
            viewModel.search(keyword.trim())
            // 这里**不写历史**（2026-12-14 第二次修正）：
            // 按输入停顿记会把 X / XZ / XZJ 三条前缀全落下（真机截图可见），
            // 而 web 的 Tv 模式只在「提交搜索」时记一条。端侧没有提交键，
            // 等价语义是「点开结果」或「离开搜索页」——见下面两处 recordSearch。
        }
        keyboard.itemAnimator = null

        results.layoutManager = BoundaryGridLayoutManager(requireContext(), 4)
        results.adapter = resultAdapter
        results.itemAnimator = null

        back.installTvFocusAnimation()
        clearHistory.installTvFocusAnimation()
        retry.installTvFocusAnimation()
        retry.setOnClickListener { viewModel.search(keyword.trim()) }
        back.setOnClickListener {
            // 离开搜索页 = 这次搜索结束，记一条（web 是「提交」时记，端侧没有提交键，
            // 用「点结果」与「离开页面」两处等价覆盖，避免前缀污染）
            recordSearch(keyword.trim())
            requireActivity().onBackPressedDispatcher.onBackPressed()
        }
        clearHistory.setOnClickListener {
            ServiceLocator.tokenStore.clearSearchHistory()
            histories = emptyList()
            bindKeywords(historyRow, histories)
            clearHistory.isVisible = false
        }
        bindKeywords(historyRow, histories)
        clearHistory.isVisible = histories.isNotEmpty()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    when (state) {
                        UiState.Loading -> {
                            // 骨架替代转圈（位来自 ListStatePresenter → LoadingPresenter）
                            val render = ListStatePresenter.search(true, null, 0, "", "")
                            skeleton.setMode(SkeletonView.Mode.GRID)
                            skeleton.isVisible = render.skeletonVisible
                            // 有关键词在途就露出转圈（列表保留旧结果时不至于"看着像没反应"）
                            progress.isVisible = true
                            results.isVisible = resultAdapter.itemCount > 0
                            message.isVisible = render.messageVisible
                            retry.isVisible = false
                        }
                        is UiState.Error -> {
                            // 错误态：文案与「无结果」不同，且有可点重试
                            val render = ListStatePresenter.search(false, RuntimeException(state.message), 0, "", "")
                            progress.isVisible = false
                            results.isVisible = render.listVisible
                            skeleton.isVisible = render.skeletonVisible
                            message.text = render.message
                            message.isVisible = render.messageVisible
                            retry.isVisible = render.action == EmptyAction.RETRY
                        }
                        is UiState.Success -> {
                            val model = deriveSearchTvModel(keyword, emptyList(), histories, state.data)
                            // 骨架屏必须显式关掉：Loading 分支把它打开了，
                            // 只关 progress 会让灰卡一直盖在内容上（用户实测反馈）
                            skeleton.isVisible = LoadingPresenter.present(false).skeletonVisible
                            progress.isVisible = false
                            resultCount.text = "共 ${model.results.size} 部"
                            resultAdapter.submitList(model.results) {
                                if (!resultsRevealed && model.results.isNotEmpty()) {
                                    resultsRevealed = true
                                    results.revealTvContent()
                                }
                            }
                            // 无结果：只给文案，不给重试入口
                            val render = ListStatePresenter.search(
                                false, null, model.results.size, model.emptyTitle, model.emptyDesc,
                            )
                            results.isVisible = render.listVisible
                            skeleton.isVisible = render.skeletonVisible
                            message.text = render.message
                            message.isVisible = render.messageVisible
                            retry.isVisible = render.action == EmptyAction.RETRY
                        }
                    }
                }
            }
        }
        keyboard.post { keyboard.requestFocus() }
    }

    /**
     * 历史搜索：一行最多 2 个、可纵向滚动（2026-12-14 用户要求）。
     *
     * 容器是纵向 LinearLayout、每行两个 chip；整块位于左栏 ScrollView 内，
     * 条目变多时由外层 ScrollView 滚动（不再自己套滚动容器，避免嵌套滚动打架）。
     */
    private fun bindKeywords(container: LinearLayout, values: List<String>) {
        container.removeAllViews()
        if (values.isEmpty()) return
        // 尺寸/字号一律取令牌（审查修正：原先写死 36 / 13f，与全站按钮档位脱钩，
        // 改档位时这里不会跟着变）。HISTORY chip 属中号档 jc_btn_h_md / jc_btn_fs_md。
        val chipHeightPx = resources.getDimensionPixelSize(R.dimen.jc_btn_h_md)
        val chipTextPx = resources.getDimensionPixelSize(R.dimen.jc_btn_fs_md)
        val gapPx = resources.getDimensionPixelSize(R.dimen.jc_space_2)
        values.take(MAX_HISTORY_CHIPS).chunked(HISTORY_CHIPS_PER_ROW).forEach { rowValues ->
            val row = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = gapPx }
            }
            rowValues.forEachIndexed { index, value ->
                val button = Button(requireContext(), null, 0, R.style.JcChip).apply {
                    text = value
                    isAllCaps = false
                    isFocusable = true
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, chipTextPx.toFloat())
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    gravity = android.view.Gravity.CENTER
                    installTvFocusAnimation()
                    setOnClickListener {
                        keyword = value
                        view?.findViewById<TextView>(R.id.search_query)?.text = value
                        submitSearch()
                    }
                }
                // 每行 2 个：两个等宽；行内只有一个时也占一半宽，视觉上对齐
                row.addView(button, LinearLayout.LayoutParams(0, chipHeightPx, 1f).apply {
                    if (index == 0) marginEnd = gapPx
                })
            }
            // 单数的行补一个空占位，保证最后一个 chip 也是半宽
            if (rowValues.size == 1) {
                row.addView(android.view.View(requireContext()),
                    LinearLayout.LayoutParams(0, chipHeightPx, 1f))
            }
            container.addView(row)
        }
    }

    private fun submitSearch() {
        keyword = keyword.trim()
        recordSearch(keyword)
        viewModel.search(keyword)
    }

    private fun openDetail(mid: Long) {
        // 点开结果 = 这次搜索确实有意图，立即记历史（不等停顿计时）
        recordSearch(keyword.trim())
        (requireActivity() as NativeShellActivity).openDetail(mid)
    }

    private fun recordSearch(value: String) {
        if (value.isBlank()) return
        val before = histories
        ServiceLocator.tokenStore.addSearchHistory(value)
        histories = ServiceLocator.tokenStore.searchHistory()
        if (histories != before) {
            view?.findViewById<LinearLayout>(R.id.search_history_row)?.let { bindKeywords(it, histories) }
            view?.findViewById<Button>(R.id.search_clear_history)?.isVisible = histories.isNotEmpty()
        }
    }

    companion object {
        fun newInstance() = SearchFragment()

        /** 键盘列数（2026-12-14 由 8 改 6，对齐参考图的六列方块） */
        private const val KEY_COLUMNS = 6

        /** 字母数字键个数：A-Z + 0-9，各占 1 格 */
        private const val ALNUM_KEY_COUNT = 36

        /** 历史搜索：一行 2 个、最多展示 8 个（4 行，超出可滚动） */
        private const val HISTORY_CHIPS_PER_ROW = 2
        private const val MAX_HISTORY_CHIPS = 8


        /**
         * 功能键跨几格：退格/空格/清空 各 2 格（一行 3 个），「搜索」占满一整行。
         * 用位置推算而不是给数据加字段 —— 键盘键位是固定序列（见 searchKeyboardKeys()）。
         */
        private fun keySpanAt(position: Int): Int = 2
    }
}
