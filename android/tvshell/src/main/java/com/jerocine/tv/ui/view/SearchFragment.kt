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

    /** 停顿计时的 Handler 与待执行的记录动作（见 scheduleHistoryRecord） */
    private val historyHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val historyRecorder = Runnable { recordSearch(keyword.trim()) }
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
            // 输入即搜之后**没有提交动作**了，历史必须另有落点（2026-12-14 用户报
            // 「搜索了但历史没显示」）。这里用「停顿即确认」：最后一次按键 1.5s 后
            // 把当前词记进历史；期间再按键就取消重排，避免把 A / AB / ABC 全记进去。
            scheduleHistoryRecord()
        }
        keyboard.itemAnimator = null

        results.layoutManager = BoundaryGridLayoutManager(requireContext(), 4)
        results.adapter = resultAdapter
        results.itemAnimator = null

        back.installTvFocusAnimation()
        clearHistory.installTvFocusAnimation()
        retry.installTvFocusAnimation()
        retry.setOnClickListener { viewModel.search(keyword.trim()) }
        back.setOnClickListener { requireActivity().onBackPressedDispatcher.onBackPressed() }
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
                            progress.isVisible = LoadingPresenter.present(true).progressVisible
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

    private fun bindKeywords(container: LinearLayout, values: List<String>) {
        container.removeAllViews()
        values.take(4).forEach { value ->
            val button = Button(requireContext(), null, 0, R.style.JcChip).apply {
                text = value
                isAllCaps = false
                isFocusable = true
                textSize = 14f
                installTvFocusAnimation()
                setOnClickListener {
                    keyword = value
                    view?.findViewById<TextView>(R.id.search_query)?.text = value
                    submitSearch()
                }
            }
            container.addView(button, LinearLayout.LayoutParams(0, JcUi.dp(requireContext(), 44), 1f).apply {
                marginEnd = JcUi.dp(requireContext(), 6)
            })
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

    /** 停顿后记历史：取消上一次排队，1.5s 内不再输入才算「输完了」 */
    private fun scheduleHistoryRecord() {
        historyHandler.removeCallbacks(historyRecorder)
        historyHandler.postDelayed(historyRecorder, HISTORY_RECORD_DELAY_MS)
    }

    private fun recordSearch(value: String) {
        if (value.isBlank()) return
        historyHandler.removeCallbacks(historyRecorder)
        val before = histories
        ServiceLocator.tokenStore.addSearchHistory(value)
        histories = ServiceLocator.tokenStore.searchHistory()
        if (histories != before) {
            view?.findViewById<LinearLayout>(R.id.search_history_row)?.let { bindKeywords(it, histories) }
            view?.findViewById<Button>(R.id.search_clear_history)?.isVisible = histories.isNotEmpty()
        }
    }

    override fun onDestroyView() {
        // 必须撤掉排队中的记录：视图没了还去 findViewById 会拿 null，且退出页面时
        // 那次「输入到一半」的关键字不该被当成一次搜索落库
        historyHandler.removeCallbacks(historyRecorder)
        super.onDestroyView()
    }

    companion object {
        fun newInstance() = SearchFragment()

        /** 键盘列数（2026-12-14 由 8 改 6，对齐参考图的六列方块） */
        private const val KEY_COLUMNS = 6

        /** 字母数字键个数：A-Z + 0-9，各占 1 格 */
        private const val ALNUM_KEY_COUNT = 36

        /** 输入停顿多久算「输完了一次搜索」（见 scheduleHistoryRecord） */
        private const val HISTORY_RECORD_DELAY_MS = 1500L

        /**
         * 功能键跨几格：退格/空格/清空 各 2 格（一行 3 个），「搜索」占满一整行。
         * 用位置推算而不是给数据加字段 —— 键盘键位是固定序列（见 searchKeyboardKeys()）。
         */
        private fun keySpanAt(position: Int): Int = 2
    }
}
