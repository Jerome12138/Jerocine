package com.jerocine.shell.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jerocine.shell.data.FilmDetailResp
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

class DetailViewModel : ViewModel() {
    private val _state = MutableStateFlow<UiState<FilmDetailResp>>(UiState.Loading)
    val state: StateFlow<UiState<FilmDetailResp>> = _state.asStateFlow()

    fun load(mid: Long) {
        _state.value = UiState.Loading
        viewModelScope.launch { _state.value = load { repo.filmDetail(mid) } }
    }
}
