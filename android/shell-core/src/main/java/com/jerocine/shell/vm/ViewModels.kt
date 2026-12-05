package com.jerocine.shell.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jerocine.shell.data.ActorFacetsResp
import com.jerocine.shell.data.CardPage
import com.jerocine.shell.data.FilmDetailResp
import com.jerocine.shell.data.HotBoardFiltersResp
import com.jerocine.shell.data.HistoryItem
import com.jerocine.shell.data.HomeResp
import com.jerocine.shell.data.ServiceLocator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val histories: List<HistoryItem> = emptyList()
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
        _state.value = UiState.Loading
        viewModelScope.launch {
            _state.value = load {
                // 并发两支：home 与 liveSources 同时发出，谁也不等谁
                val homeDeferred = async { repo.home() }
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
                HomeDashboard(home = home, histories = histories)
            }
        }
    }
}

class ActorViewModel : ViewModel() {

    private val _state = MutableStateFlow<UiState<ActorPage>>(UiState.Loading)
    val state: StateFlow<UiState<ActorPage>> = _state.asStateFlow()

    private val _facets = MutableStateFlow<ActorFacetsResp?>(null)
    val facets: StateFlow<ActorFacetsResp?> = _facets.asStateFlow()

    var actorName: String = ""
        private set

    fun load(name: String, yearFrom: Int? = null, yearTo: Int? = null, pid: Long? = null, page: Int = 1) {
        actorName = name
        val query = ActorQuery.of(name = name, yearFrom = yearFrom, yearTo = yearTo, pid = pid, page = page)
        if (query == null) {
            _state.value = UiState.Success(ActorPages.fromSuccess(CardPage(), page, ActorQuery.PAGE_SIZE))
            return
        }
        _state.value = UiState.Loading
        viewModelScope.launch {
            // facets 只在首次进入取一次，翻页不重复取
            if (_facets.value == null) {
                _facets.value = runCatching { ServiceLocator.api.actorFacets(name) }.getOrNull()
            }
            _state.value = load {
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
        val query = HotBoardQuery.of(board, pid, year, area, language, sort, page)
        _state.value = UiState.Loading
        viewModelScope.launch {
            // facets 只在首次进入取一次，翻页/筛选都不重复取
            if (_facets.value == null) {
                _facets.value = runCatching { ServiceLocator.api.hotBoardFilters() }.getOrNull()
            }
            _state.value = load {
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
        }
    }
}

class DetailViewModel : ViewModel() {
    private val _state = MutableStateFlow<UiState<FilmDetailResp>>(UiState.Loading)
    val state: StateFlow<UiState<FilmDetailResp>> = _state.asStateFlow()

    fun load(mid: Long) {
        _state.value = UiState.Loading
        viewModelScope.launch { _state.value = load { repo.filmDetail(mid) } }
    }
}
