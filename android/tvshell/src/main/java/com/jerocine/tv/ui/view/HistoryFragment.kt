package com.jerocine.tv.ui.view

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.NativeShellActivity
import com.jerocine.tv.R
import com.jerocine.shell.data.HistoryItem
import com.jerocine.shell.data.resumeEpisodeIndex
import com.jerocine.shell.data.LiveLastViewed
import com.jerocine.shell.platform.LiveLastViewedStore
import com.jerocine.shell.data.LocalHistoryRecord
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.vm.EmptyAction
import com.jerocine.shell.vm.ListStatePresenter
import com.jerocine.shell.data.SkipDefaults
import com.jerocine.shell.playback.buildNativePlayerPayload
import com.jerocine.tv.player.launchNativePlayer
import com.jerocine.shell.vm.groupHistoryForTv
import com.jerocine.shell.vm.flattenHistoryRows
import kotlinx.coroutines.launch

class HistoryFragment : Fragment(R.layout.fragment_history) {
    private val initialFocus = com.jerocine.shell.focus.InitialContentFocus.Claim()
    private val historyAdapter = HistoryAdapter(::handleHistoryClick)
    private var items = emptyList<HistoryItem>()
    private var manageMode = false
    private var contentRevealed = false
    /** 首次拉取完成标志：onResume 里据此决定是否重新绑定（让直播条目时间跟随） */
    private var itemsInitialized = false

    /** 取数失败时的提示文案（空 = 没失败）；失败也必须有可见反馈，不能白屏 */
    private var failedMessage = ""

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val list = view.findViewById<RecyclerView>(R.id.history_list)
        val manage = view.findViewById<Button>(R.id.history_manage)
        val clear = view.findViewById<Button>(R.id.history_clear)
        val login = view.findViewById<Button>(R.id.history_login)
        val back = view.findViewById<ImageButton>(R.id.history_back)
        contentRevealed = false
        // 顶行按 ↑ 由统一交接规则找工具栏返回按钮（见 BoundaryFocus）：
        // 列表首行是不可聚焦的日期标题，本列表内没有上行 neighbor，直接跨到列表外
        val layoutManager = BoundaryGridLayoutManager(requireContext(), COLUMN_COUNT)
        layoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int =
                if (historyAdapter.getItemViewType(position) == HistoryAdapter.TYPE_HEADER) COLUMN_COUNT else 1
        }
        list.layoutManager = layoutManager
        list.adapter = historyAdapter
        // 卡片自身不带外边距（见 JcFilmCard.create），间距统一由装饰器加在项与项之间，
        // 这样列表首尾不会多出一截，四周留白只由容器 padding 决定。
        list.addItemDecoration(
            CardGapDecoration(resources.getDimensionPixelSize(R.dimen.jc_poster_grid_gap)),
        )
        list.itemAnimator = null

        listOf<View>(back, login, manage, clear).forEach { control ->
            control.installTvFocusAnimation()
        }
        back.setOnClickListener { requireActivity().onBackPressedDispatcher.onBackPressed() }
        login.isVisible = !ServiceLocator.isLoggedIn
        login.setOnClickListener { (requireActivity() as NativeShellActivity).openLogin() }
        manage.setOnClickListener {
            manageMode = !manageMode
            historyAdapter.manageMode = manageMode
            manage.text = if (manageMode) "完成" else "管理"
            manage.isSelected = manageMode
        }
        clear.setOnClickListener { clearHistory() }
        loadHistory()
    }

    override fun onResume() {
        super.onResume()
        // 从播放器返回后重新绑定：让「直播」条目的时间/排序跟着更新（不重新拉网）
        if (itemsInitialized) bindItems()
    }

    /** 本机是否有「直播」上次观看记忆（决定空态与清空按钮） */
    private fun hasLiveEntry(): Boolean = LiveLastViewed.read(LiveLastViewedStore.open(requireContext())) != null

    /**
     * 「直播」条目：把整个直播当**一个影片**（伪 mid），只记最新一条，**按播放时间参与排序**（不置顶）。
     * 展示用字段寄存在 cName(源名) / remarks(频道名) 上，封面由 HistoryAdapter 用矢量图标渲染。
     */
    private fun historyWithLive(): List<HistoryItem> {
        val selection = LiveLastViewed.read(LiveLastViewedStore.open(requireContext())) ?: return items
        val live = HistoryItem(
            mid = LiveLastViewed.LIVE_HISTORY_MID,
            name = "直播",
            cName = selection.sourceName,
            remarks = selection.channelName,
            updatedAt = selection.ts,
            createdAt = selection.ts,
        )
        // 统一按时间倒序，直播条目落进对应时间桶的对应位置
        return (items + live).sortedByDescending { it.updatedAt }
    }

    private fun loadHistory() {
        showLoading(true)
        viewLifecycleOwner.lifecycleScope.launch {
            // 取数异常**必须兜住**（2026-12-15）：原来没有 try/catch，接口一失败
            // 整个协程就静默中断 —— items 保持空、loading 一直转，用户看到的是"进入历史页没有数据"。
            // 现在失败时保留已有内容并给出提示文案，页面始终可退出。
            val loaded = runCatching {
                if (ServiceLocator.isLoggedIn) {
                    ServiceLocator.userRepository.historyList(page = 1, size = 60)
                } else {
                    ServiceLocator.tokenStore.localHistories().map { it.toHistoryItem() }
                }
            }
            loaded.onSuccess { items = it }
            loaded.onFailure { failure ->
                if (!itemsInitialized) items = emptyList()
                failedMessage = failure.message?.takeIf { it.isNotBlank() } ?: "观看历史加载失败"
            }
            itemsInitialized = true
            bindItems()
            showLoading(false)
        }
    }

    private fun bindItems() {
        val view = view ?: return
        val rows = flattenHistoryRows(groupHistoryForTv(historyWithLive()))
        historyAdapter.submitList(rows) {
            if (!contentRevealed) {
                contentRevealed = true
                val target = if (items.isEmpty()) {
                    view.findViewById<View>(R.id.history_message)
                } else {
                    view.findViewById<View>(R.id.history_list)
                }
                target.revealTvContent()
                // 首次有数据时把焦点交给列表（用户：进入页面不该先停在返回按钮上）
                if (initialFocus.claim(items.isNotEmpty())) {
                    target.post { target.requestFocus() }
                }
            }
        }
        view.findViewById<TextView>(R.id.history_subtitle).text = if (ServiceLocator.isLoggedIn) {
            "云端进度 · 跨设备同步 · 共 ${items.size} 条"
        } else {
            "本地历史 · 仅当前设备 · 共 ${items.size} 条"
        }
        // 空态统一判定：未登录 → 导向登录（history_login），登录后空 → 只给文案，都不给重试
        val emptyRender = ListStatePresenter.history(items.size, hasLiveEntry(), ServiceLocator.isLoggedIn)
        view.findViewById<TextView>(R.id.history_message).apply {
            // 有失败就优先显示失败原因（列表为空时用户至少知道"是加载失败"而不是"我没有历史"）
            if (failedMessage.isNotBlank() && items.isEmpty()) {
                text = failedMessage
                isVisible = true
            } else {
                text = emptyRender.message
                isVisible = emptyRender.messageVisible
            }
        }
        view.findViewById<Button>(R.id.history_login).isVisible =
            emptyRender.action == EmptyAction.LOGIN || (emptyRender.action == EmptyAction.NONE && !ServiceLocator.isLoggedIn)
        view.findViewById<RecyclerView>(R.id.history_list).isVisible = items.isNotEmpty()
        view.findViewById<Button>(R.id.history_manage).isVisible = items.isNotEmpty()
        // 「清空」在仅有直播条目时也要可用(否则清不掉那条本地条目)
        view.findViewById<Button>(R.id.history_clear).isVisible = items.isNotEmpty() || hasLiveEntry()
        if (items.isEmpty()) {
            manageMode = false
            historyAdapter.manageMode = false
            view.findViewById<Button>(R.id.history_manage).apply {
                text = "管理"
                isSelected = false
            }
        }
    }

    private fun handleHistoryClick(history: HistoryItem) {
        if (manageMode) deleteHistory(history) else startPlayback(history)
    }

    private fun deleteHistory(history: HistoryItem) {
        // 「直播」条目是本地专用：删除 = 清掉上次直播记忆
        if (history.mid == LiveLastViewed.LIVE_HISTORY_MID) {
            LiveLastViewed.clear(LiveLastViewedStore.open(requireContext()))
            bindItems()
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val deleted = if (ServiceLocator.isLoggedIn) {
                ServiceLocator.userRepository.historyDelete(history.mid)
            } else {
                ServiceLocator.tokenStore.deleteLocalHistory(history.mid)
            }
            if (deleted) {
                items = items.filterNot { it.mid == history.mid }
                bindItems()
            }
        }
    }

    private fun clearHistory() {
        viewLifecycleOwner.lifecycleScope.launch {
            val cleared = if (ServiceLocator.isLoggedIn) {
                ServiceLocator.userRepository.historyClear()
            } else {
                ServiceLocator.tokenStore.clearLocalHistory()
            }
            if (cleared) {
                items = emptyList()
                manageMode = false
                historyAdapter.manageMode = false
                // 清空历史同时清掉「直播」条目（它不属后端历史，是本地专用）
                LiveLastViewed.clear(LiveLastViewedStore.open(requireContext()))
                bindItems()
            }
        }
    }

    private fun startPlayback(history: HistoryItem) {
        // 「直播」伪条目：不进影片播放链路，直接进直播（从上次频道起播）
        if (history.mid == LiveLastViewed.LIVE_HISTORY_MID) {
            (requireActivity() as NativeShellActivity).openLive()
            return
        }
        val status = view?.findViewById<TextView>(R.id.history_play_status) ?: return
        status.text = "正在准备播放..."
        status.isVisible = true
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching {
                val info = ServiceLocator.repository.playInfo(
                    history.mid,
                    history.source().ifBlank { null },
                    history.episodeNumber(),
                )
                val source = history.source().ifBlank { info.currentSource }
                val selected = info.detail.sources.firstOrNull { it.id == source }
                    ?: info.detail.sources.firstOrNull { it.id == info.currentSource }
                    ?: info.detail.sources.firstOrNull()
                val isSeries = selected != null && selected.episodes.size > 1
                // P0-3c: 先按 epid 在目标源里重定位集下标（源内集序变化时老下标会失效），未命中回退老下标
                // M1（2026-11-11 评审）：候选列表必须与 `buildNativePlayerPayload` 的
                // `requestedEpisode` **同口径**（那里是**过滤空 link 后**的下标）——否则源内存在
                // 空 link 集时，epid 定位出的下标被当成"过滤后下标"使用 ⇒ 续播落到相邻集 ✗。
                // 回退值 `episodeNumber()` 也是这套口径（历史里存的就是 payload 的 startIndex）。
                val playableEpisodes = selected?.episodes.orEmpty().filter { it.link.isNotBlank() }
                val episodeIndex = resumeEpisodeIndex(
                    history.epid,
                    history.episodeNumber(),
                    playableEpisodes,
                )
                val remoteSkip = if (ServiceLocator.isLoggedIn) {
                    ServiceLocator.userRepository.skipFor(history.mid)
                } else {
                    null
                }
                val skip = remoteSkip ?: ServiceLocator.tokenStore.localSkipFor(history.mid)
                buildNativePlayerPayload(
                    info = info,
                    requestedSource = source,
                    requestedEpisode = episodeIndex,
                    skipIntroSec = skip?.intro ?: if (isSeries) SkipDefaults.INTRO else 0,
                    skipOutroSec = skip?.outro ?: if (isSeries) SkipDefaults.OUTRO else 0,
                    resumeSec = history.resumeSeconds(),
                ) ?: error("播放地址为空")
            }.onSuccess { payload ->
                // 2026-12-25: 无论是否登录都写本地历史（冷启动继续观看弹窗读本地记录）
                run {
                    val card = history.previewCard()
                    ServiceLocator.tokenStore.upsertLocalHistory(
                        LocalHistoryRecord(
                            mid = history.mid,
                            source = payload.currentSourceId,
                            episodeIndex = payload.startIndex,
                            progress = history.resumeSeconds(),
                            duration = history.duration,
                            name = card.name,
                            cover = card.cover,
                            cName = card.cName,
                            remarks = card.remarks,
                            // U6（2026-11-11 拍板按 c）：只写**服务端下发**的身份（端侧不再自算）。
                            // `history.epid` 正是服务端下发的值（本地的"切集作废"由 TokenStore 保证，
                            // 服务端侧由 H4 的 CASE 保证）⇒ 直接沿用，不产生第二种变体；
                            // 重定位后的下标（`episodeIndex`）只用于 `requestedEpisode`，不回写身份。
                            epid = history.epid,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
                status.isVisible = false
                launchNativePlayer(requireContext(), payload)
            }.onFailure {
                status.text = it.message ?: "播放失败"
            }
        }
    }

    private fun showLoading(loading: Boolean) {
        view?.findViewById<ProgressBar>(R.id.history_progress)?.isVisible = loading
        if (loading) {
            view?.findViewById<RecyclerView>(R.id.history_list)?.isVisible = false
            view?.findViewById<TextView>(R.id.history_message)?.isVisible = false
        }
    }

    companion object {
        private const val COLUMN_COUNT = 6
        fun newInstance() = HistoryFragment()
    }
}
