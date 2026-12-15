package com.jerocine.shell.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jerocine.shell.data.ActorFacetsResp
import com.jerocine.shell.data.Card
import com.jerocine.shell.data.CardPage
import com.jerocine.shell.data.FilmDetailResp
import com.jerocine.shell.data.HotBoardFiltersResp
import com.jerocine.shell.data.HistoryItem
import com.jerocine.shell.data.HomeResp
import com.jerocine.shell.data.ServiceLocator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

private val repo get() = ServiceLocator.repository
private val userRepo get() = ServiceLocator.userRepository

private suspend fun <T> load(block: suspend () -> T): UiState<T> =
    try {
        UiState.Success(block())
    } catch (e: Exception) {
        UiState.Error(e.message ?: "未知错误")
    }

data class HomeDashboard(
    val home: HomeResp,
    val histories: List<HistoryItem> = emptyList(),
    /**
     * 后台轮播位（2026-12-13）：hero 的**首选**数据源。
     * 取不到（接口失败）时为空 → hero 回退影片派生，与 web 的兜底口径一致。
     */
    val banners: List<com.jerocine.shell.data.BannerItem> = emptyList(),
)

class HomeViewModel : ViewModel() {
    private val _state = MutableStateFlow<UiState<HomeDashboard>>(UiState.Loading)
    val state: StateFlow<UiState<HomeDashboard>> = _state.asStateFlow()

    /**
     * 直播源状态**独立成流**（M6 Task 32 第二轮）：首页首屏不等它，
     * 它回来了再补上直播卡的显隐，避免「首屏要等两支都回来」的退步。
     */
    private val _liveSources = MutableStateFlow<LiveSourcesState>(LiveSourcesState.NotRequested)
    val liveSources: StateFlow<LiveSourcesState> = _liveSources.asStateFlow()

    init { refresh() }

    fun refresh() {
        // 冷启动先用上次落盘快照把界面填满（否则每次打开都是灰色骨架块），
        // 再让网络刷新覆盖它。快照过期/损坏/不存在时 loadSnapshot 返回 null，
        // 此时才进 Loading 态。顺序与失败保留策略都在 CacheFirst 里，已单测覆盖。
        val cached = repo.homeSnapshot()
        if (cached != null) {
            _state.value = UiState.Success(
                HomeDashboard(home = cached, histories = localHistoriesForFirstFrame()),
            )
        } else {
            _state.value = UiState.Loading
        }
        viewModelScope.launch {
            val result = load {
                // 并发两支：home 与 liveSources 同时发出，谁也不等谁
                val homeDeferred = async { repo.home() }
                // 轮播位与 home 并发；失败静默为空 → hero 回退影片派生（web 同口径）
                val bannersDeferred = async { runCatching { repo.banners() }.getOrDefault(emptyList()) }
                val liveDeferred = async {
                    runCatching { ServiceLocator.liveRepository.sources() }
                        .fold(
                            onSuccess = { sources -> LiveSourcesState.Ok(sources.size) },
                            // 失败不外抛、也不隐藏卡片（fail-open），只把状态记下来
                            onFailure = { error -> LiveSourcesState.Failed(error.message) },
                        )
                }
                // 直播源结果先在后台落到独立流里，不参与下面的返回值
                launch {
                    _liveSources.value = liveDeferred.await()
                }
                val home = homeDeferred.await()
                val histories = if (ServiceLocator.isLoggedIn) {
                    userRepo.historyList(page = 1, size = 3)
                } else {
                    ServiceLocator.tokenStore.localHistories().take(3).map { it.toHistoryItem() }
                }
                HomeDashboard(home = home, histories = histories, banners = bannersDeferred.await())
            }
            // 已经用快照填满界面时，网络失败**不清空内容**（否则断网冷启动会从
            // 「有内容」跳成「错误页」，比直接显示旧内容更糟）；错误态留给「无快照」场景。
            if (cached != null && result is UiState.Error) return@launch
            _state.value = result
        }
    }

    /** 首帧快照阶段的历史：只读本地，不发网络（冷启动不能为了它再等一次请求） */
    private fun localHistoriesForFirstFrame(): List<com.jerocine.shell.data.HistoryItem> =
        runCatching {
            ServiceLocator.tokenStore.localHistories().take(3).map { it.toHistoryItem() }
        }.getOrDefault(emptyList())
}

class ActorViewModel : ViewModel() {

    private val _state = MutableStateFlow<UiState<ActorPage>>(UiState.Loading)
    val state: StateFlow<UiState<ActorPage>> = _state.asStateFlow()

    private val _facets = MutableStateFlow<ActorFacetsResp?>(null)
    val facets: StateFlow<ActorFacetsResp?> = _facets.asStateFlow()

    var actorName: String = ""
        private set

    private var lastYearFrom: Int? = null
    private var lastYearTo: Int? = null
    private var lastPid: Long? = null
    private var currentPage = 1
    private var hasNext = false
    private var loadingMore = false

    /** 追加中的状态（列表底部显示「加载中…」） */
    private val _loadingMoreState = MutableStateFlow(false)
    val loadingMoreState: StateFlow<Boolean> = _loadingMoreState.asStateFlow()

    fun load(name: String, yearFrom: Int? = null, yearTo: Int? = null, pid: Long? = null, page: Int = 1) {
        actorName = name
        lastYearFrom = yearFrom
        lastYearTo = yearTo
        lastPid = pid
        currentPage = 1
        fetch(name = name, yearFrom = yearFrom, yearTo = yearTo, pid = pid, page = 1, append = false)
    }

    /** 列表滚到底自动续页（分页按钮已移除） */
    fun loadMore() {
        if (actorName.isBlank() || !hasNext || loadingMore) return
        fetch(name = actorName, yearFrom = lastYearFrom, yearTo = lastYearTo, pid = lastPid, page = currentPage + 1, append = true)
    }

    fun canLoadMore(): Boolean = hasNext && !loadingMore

    private fun fetch(name: String, yearFrom: Int?, yearTo: Int?, pid: Long?, page: Int, append: Boolean) {
        val query = ActorQuery.of(name = name, yearFrom = yearFrom, yearTo = yearTo, pid = pid, page = page)
        if (query == null) {
            if (!append) _state.value = UiState.Success(ActorPages.fromSuccess(CardPage(), page, ActorQuery.PAGE_SIZE))
            return
        }
        if (!append) _state.value = UiState.Loading
        viewModelScope.launch {
            // facets 只在首次进入取一次，续页不重复取
            if (_facets.value == null) {
                _facets.value = runCatching { ServiceLocator.api.actorFacets(name) }.getOrNull()
            }
            if (append) {
                loadingMore = true
                _loadingMoreState.value = true
            }
            val result = load {
                runCatching {
                    ServiceLocator.api.byActor(
                        name = name,
                        yearFrom = query["yearFrom"]?.toIntOrNull(),
                        yearTo = query["yearTo"]?.toIntOrNull(),
                        pid = query["pid"]?.toLongOrNull(),
                        page = query["page"]?.toIntOrNull() ?: 1,
                        size = ActorQuery.PAGE_SIZE,
                    )
                }.fold(
                    onSuccess = { resp -> ActorPages.fromSuccess(resp, page, ActorQuery.PAGE_SIZE) },
                    onFailure = { error -> ActorPages.fromFailure(error, page) },
                )
            }
            when (result) {
                is UiState.Success -> {
                    val pageData = result.data
                    hasNext = pageData.hasNext
                    currentPage = page
                    _state.value = if (append) {
                        val base = (_state.value as? UiState.Success)?.data
                        UiState.Success(
                            pageData.copy(
                                items = InfinitePages.append(base?.items.orEmpty(), pageData.items),
                            ),
                        )
                    } else {
                        UiState.Success(pageData)
                    }
                }
                is UiState.Error -> {
                    // 追加失败不清空已展示列表：只把「还有下一页」关掉，避免无限重试
                    if (append) {
                        hasNext = false
                    } else {
                        _state.value = result
                    }
                }
                UiState.Loading -> Unit
            }
            if (append) {
                loadingMore = false
                _loadingMoreState.value = false
            }
        }
    }
}

class HotBoardViewModel : ViewModel() {

    private val _state = MutableStateFlow<UiState<HotBoardPage>>(UiState.Loading)
    val state: StateFlow<UiState<HotBoardPage>> = _state.asStateFlow()

    private val _facets = MutableStateFlow<HotBoardFiltersResp?>(null)
    val facets: StateFlow<HotBoardFiltersResp?> = _facets.asStateFlow()

    /**
     * 切榜时的 sort 策略（写清，不留给人猜）：
     * - 选中**具体榜单**：若当前 sort 是 [HotBoardQuery.SORT_RANK] 保留，否则**保持当前值**
     *   ——用户显式选过「评分」再切榜，不该被悄悄改回榜位；
     *   「选具体榜自动切榜位」只在用户从未显式选过 sort（即 sort 仍为缺省 hot）时发生，
     *   由调用方先判断再传入，VM 本身不猜。
     * - 回到**全部榜单**：`rank` 不成立，由 [HotBoardQuery.sortOrDefault] 统一回落 hot。
     */
    fun load(
        board: String? = null,
        pid: Long? = null,
        year: Int? = null,
        area: String? = null,
        language: String? = null,
        sort: String? = null,
        page: Int = 1,
    ) {
        lastBoard = board
        lastPid = pid
        lastYear = year
        lastArea = area
        lastLanguage = language
        lastSort = sort
        currentPage = 1
        fetch(board = board, pid = pid, year = year, area = area, language = language, sort = sort, page = 1, append = false)
    }

    private var lastBoard: String? = null
    private var lastPid: Long? = null
    private var lastYear: Int? = null
    private var lastArea: String? = null
    private var lastLanguage: String? = null
    private var lastSort: String? = null
    private var currentPage = 1
    private var hasNext = false
    private var loadingMore = false

    private val _loadingMoreState = MutableStateFlow(false)
    val loadingMoreState: StateFlow<Boolean> = _loadingMoreState.asStateFlow()

    /** 列表滚到底自动续页（分页按钮已移除，与分类库/演员页同口径） */
    fun loadMore() {
        if (!hasNext || loadingMore) return
        fetch(
            board = lastBoard, pid = lastPid, year = lastYear, area = lastArea,
            language = lastLanguage, sort = lastSort, page = currentPage + 1, append = true,
        )
    }

    fun canLoadMore(): Boolean = hasNext && !loadingMore

    private fun fetch(
        board: String?,
        pid: Long?,
        year: Int?,
        area: String?,
        language: String?,
        sort: String?,
        page: Int,
        append: Boolean,
    ) {
        val query = HotBoardQuery.of(board, pid, year, area, language, sort, page)
        if (!append) _state.value = UiState.Loading
        viewModelScope.launch {
            // facets 只在首次进入取一次，续页/筛选都不重复取
            if (_facets.value == null) {
                _facets.value = runCatching { ServiceLocator.api.hotBoardFilters() }.getOrNull()
            }
            if (append) {
                loadingMore = true
                _loadingMoreState.value = true
            }
            val result = load {
                runCatching {
                    ServiceLocator.api.hotBoard(
                        board = query["board"],
                        pid = query["pid"]?.toLongOrNull(),
                        year = query["year"]?.toIntOrNull(),
                        area = query["area"],
                        language = query["language"],
                        // sort 一律来自 HotBoardQuery（唯一缺省点），本类不出现字面量
                        sort = query.getValue("sort"),
                        page = query["page"]?.toIntOrNull() ?: 1,
                        size = HotBoardQuery.PAGE_SIZE,
                    )
                }.fold(
                    onSuccess = { resp -> HotBoardPages.fromSuccess(resp, page, HotBoardQuery.PAGE_SIZE) },
                    onFailure = { error -> HotBoardPages.fromFailure(error, page) },
                )
            }
            when (result) {
                is UiState.Success -> {
                    val pageData = result.data
                    hasNext = pageData.hasNext
                    currentPage = page
                    _state.value = if (append) {
                        val base = (_state.value as? UiState.Success)?.data
                        UiState.Success(
                            pageData.copy(
                                items = InfinitePages.append(base?.items.orEmpty(), pageData.items),
                            ),
                        )
                    } else {
                        UiState.Success(pageData)
                    }
                }
                is UiState.Error -> {
                    if (append) {
                        hasNext = false
                    } else {
                        _state.value = result
                    }
                }
                UiState.Loading -> Unit
            }
            if (append) {
                loadingMore = false
                _loadingMoreState.value = false
            }
        }
    }
}

/**
 * 详情页 VM —— **两步加载**（2026-12-15 用户反馈「详情页请求有点慢」）。
 *
 * 原来只有一个 `filmDetail(mid)`：服务端把「详情 + 相关推荐」串起来算完才返回，
 * 冷缓存下详情页要等推荐（候选池查询 + 相关性抽样，比详情本身重）才出画面。
 *
 * 现在拆开：
 * 1. [state] 只等**主信息**（`films/{mid}?related=0`）→ 页面立即渲染标题/海报/源/集；
 * 2. [related] 单独拉 `/films/{mid}/related` → 到了再填推荐行。
 *
 * 推荐失败**不影响**主信息（与原来"忽略推荐错误"口径一致）；主信息失败才进 Error。
 */
class DetailViewModel : ViewModel() {
    private val _state = MutableStateFlow<UiState<FilmDetailResp>>(UiState.Loading)
    val state: StateFlow<UiState<FilmDetailResp>> = _state.asStateFlow()

    private val _related = MutableStateFlow<List<Card>>(emptyList())
    val related: StateFlow<List<Card>> = _related.asStateFlow()

    private var relatedJob: Job? = null

    fun load(mid: Long) {
        _state.value = UiState.Loading
        _related.value = emptyList()
        relatedJob?.cancel()
        viewModelScope.launch {
            val main = load { repo.filmDetailMain(mid) }
            _state.value = main
            if (main is UiState.Success) {
                // 主信息已经可显示了，推荐**不阻塞**它：另起协程补
                fetchRelated(mid)
            }
        }
    }

    /** 补推荐；失败静默（推荐是锦上添花，不该让整页进错误态）。 */
    private fun fetchRelated(mid: Long) {
        relatedJob = viewModelScope.launch {
            val cards = runCatching { repo.filmRelated(mid) }.getOrDefault(emptyList())
            if (cards.isNotEmpty()) _related.value = cards
        }
    }
}
