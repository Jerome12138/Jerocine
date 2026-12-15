package com.jerocine.shell.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jerocine.shell.data.Card
import com.jerocine.shell.data.ClassifyResp
import com.jerocine.shell.data.FilmFilters
import com.jerocine.shell.data.FilterTag
import com.jerocine.shell.data.PageMeta
import com.jerocine.shell.data.ServiceLocator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val repo get() = ServiceLocator.repository

class SearchViewModel : ViewModel() {
    private val _state = MutableStateFlow<UiState<List<Card>>>(UiState.Success(emptyList()))
    val state: StateFlow<UiState<List<Card>>> = _state.asStateFlow()
    private var searchJob: Job? = null

    fun search(keyword: String) {
        searchJob?.cancel()
        if (keyword.isBlank()) { _state.value = UiState.Success(emptyList()); return }
        _state.value = UiState.Loading
        searchJob = viewModelScope.launch {
            _state.value = try {
                UiState.Success(repo.films(keyword = keyword).list)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                UiState.Error(e.message ?: "搜索失败")
            }
        }
    }
}

class CategoryViewModel : ViewModel() {
    private val _state = MutableStateFlow<UiState<ClassifyResp>>(UiState.Loading)
    val state: StateFlow<UiState<ClassifyResp>> = _state.asStateFlow()

    fun load(pid: Long) {
        _state.value = UiState.Loading
        viewModelScope.launch {
            _state.value = try {
                UiState.Success(repo.classify(pid))
            } catch (e: Exception) {
                UiState.Error(e.message ?: "加载失败")
            }
        }
    }
}

class CategoryLibraryViewModel : ViewModel() {
    private val _state = MutableStateFlow<UiState<CategoryLibraryContent>>(UiState.Loading)
    val state: StateFlow<UiState<CategoryLibraryContent>> = _state.asStateFlow()
    private var currentPid = 0L
    private var currentPage = 1
    private var filters = FilmFilters()
    private var selections: Map<String, String> = emptyMap()
    private var loadJob: Job? = null
    /** 是否还有下一页（滚动加载的闸门）；由上一页返回的 page 元信息算出 */
    private var hasNext = false
    /** 是否已有在途加载（防滚动抖动重复请求） */
    private var inFlight = false

    /** 下拉加载状态：true 表示正在追加下一页（footer 显示「加载中…」） */
    private val _loadingMore = MutableStateFlow(false)
    val loadingMore: StateFlow<Boolean> = _loadingMore.asStateFlow()

    fun load(pid: Long, sort: String) {
        currentPid = pid
        currentPage = 1
        selections = if (sort.isBlank()) emptyMap() else mapOf("Sort" to sort)
        refresh(loadFilters = true, append = false)
    }

    fun selectFilter(key: String, value: String) {
        if (key !in FILTER_KEYS || selections[key].orEmpty() == value) return
        selections = selections + (key to value)
        currentPage = 1
        refresh(loadFilters = false, append = false)
    }

    /** 之前的分页按钮已移除，列表滚到底自动续页 */
    fun loadMore() {
        val content = (_state.value as? UiState.Success)?.data ?: return
        if (!hasNext || inFlight) return
        currentPage += 1
        refresh(loadFilters = false, append = true)
    }

    fun canLoadMore(): Boolean = hasNext && !inFlight

    private fun setLoadingMore(value: Boolean) {
        inFlight = value
        _loadingMore.value = value
    }

    private fun refresh(loadFilters: Boolean, append: Boolean) {
        // 追加时不能取消在途请求后的旧 state；重置时才取消
        if (!append) loadJob?.cancel()
        // 切筛选 / 换页 / 重载**一律进 Loading**（2026-12-15 用户反馈）：
        // 原来只在"还没有过一次成功"时才置 Loading，于是点筛选后列表还是旧内容、
        // 也没有任何加载提示 —— 用户看不出在取数据。
        // 列表本身由 Fragment 保留（不闪、不丢焦点），加载提示由 Fragment 的转圈给出。
        if (!append) _state.value = UiState.Loading
        val pid = currentPid
        val pageNumber = currentPage
        val selected = selections
        val base = if (append) (_state.value as? UiState.Success)?.data else null
        loadJob = viewModelScope.launch {
            if (append) setLoadingMore(true)
            try {
                val next = try {
                    if (loadFilters) {
                        filters = try {
                            repo.filters(pid)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            FilmFilters()
                        }
                    }
                    repo.films(
                        pid = pid,
                        category = selected["Category"]?.toLongOrNull(),
                        plot = selected["Plot"].nullIfBlank(),
                        area = selected["Area"].nullIfBlank(),
                        language = selected["Language"].nullIfBlank(),
                        year = selected["Year"]?.toIntOrNull(),
                        sort = selected["Sort"].nullIfBlank(),
                        current = pageNumber,
                        size = 48,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (append) {
                        // 追加失败不能把已展示的列表清空：只回退页码，保留原内容
                        currentPage = pageNumber - 1
                        _state.value = UiState.Success(base ?: CategoryLibraryContent(filters))
                    } else {
                        _state.value = UiState.Error(e.message ?: "加载失败")
                    }
                    return@launch
                }
                val merged = if (append) {
                    InfinitePages.append(base?.films.orEmpty(), next.list)
                } else {
                    next.list
                }
                hasNext = when {
                    next.page.pageCount > 0 -> pageNumber < next.page.pageCount
                    else -> next.list.size >= 48
                }
                _state.value = UiState.Success(
                    CategoryLibraryContent(filters, merged, next.page, selected),
                )
            } finally {
                if (append) setLoadingMore(false)
            }
        }
    }

    private fun String?.nullIfBlank(): String? = this?.takeIf(String::isNotBlank)

    companion object {
        private val FILTER_KEYS = setOf("Category", "Plot", "Area", "Language", "Year", "Sort")
    }
}

data class CategoryLibraryContent(
    val filters: FilmFilters = FilmFilters(),
    val films: List<Card> = emptyList(),
    val page: PageMeta = PageMeta(),
    val selections: Map<String, String> = emptyMap(),
)

data class CategoryFilterGroup(
    val key: String,
    val title: String,
    val options: List<FilterTag>,
    val current: String,
)

/**
 * 片库左栏的筛选组。
 *
 * 2026-12-14 用户：**每组前面都要有「全部」作为默认选项**。
 * 服务端只下发具体取值（年份/地区/类型…），取消筛选在原实现里没有入口 ——
 * 选中某个值之后就只能选另一个值，回不到「不筛」。这里统一在首位补一项
 * `value = ""`（空串 = 不带该参数，「全部」因此天然是默认选中项）。
 */
fun categoryFilterGroups(content: CategoryLibraryContent): List<CategoryFilterGroup> =
    content.filters.sortList.mapNotNull { key ->
        content.filters.tags[key]?.takeIf { it.isNotEmpty() }?.let { options ->
            CategoryFilterGroup(
                key = key,
                title = content.filters.titles[key].orEmpty().ifBlank { key },
                options = withAllOption(key, options),
                current = content.selections[key].orEmpty(),
            )
        }
    }

/**
 * 片库左栏的一行：**组标题**（跨整行）或**一枚筛选项**（占 1 列）。
 *
 * 2026-12-15：左栏从"每组一个嵌套 RecyclerView"改成一个平铺列表，
 * 每一行用这个模型表达。摊平的原因见 [categoryFilterRows]。
 */
sealed interface CategoryFilterRow {
    data class Title(val key: String, val text: String) : CategoryFilterRow
    data class Chip(val key: String, val tag: FilterTag, val selected: Boolean) : CategoryFilterRow
}

/**
 * 把「按组」的筛选数据摊平成单列表的行序列（2026-12-15）。
 *
 * 为什么摊平：原来是 `RecyclerView(竖向) → 每组一个 item → item 内再套 RecyclerView(4 列)`，
 * 一页 7 个嵌套 RecyclerView。每个嵌套列表都是一个独立焦点域，D-pad 在
 * "组内最后一行按 ↓" 时框架找不到下一行、又不肯跨出子列表，于是焦点就地卡住
 * （用户报「只能切一个筛选组」「排序项看不到」，实测日志：按一次 ↓ 后焦点已离开列表）。
 *
 * 摊平后左栏**只有一个 RecyclerView**：标题行 spanSize = 列数（跨整行），
 * chip 各占 1 列。上下左右全在同一焦点域内，由框架原生处理。
 */
fun categoryFilterRows(groups: List<CategoryFilterGroup>): List<CategoryFilterRow> =
    groups.flatMap { group ->
        buildList {
            add(CategoryFilterRow.Title(group.key, group.title))
            group.options.forEach { tag ->
                add(CategoryFilterRow.Chip(group.key, tag, tag.value == group.current))
            }
        }
    }

/** 「全部」筛选项：value 为空串 ⇒ 请求时不带该维度参数 */
val ALL_FILTER_TAG = FilterTag(name = "全部", value = "")

/** 排序维度：单选且恒有值，「全部」在这里没有语义（用户 2026-12-14 明确指出） */
private const val KEY_SORT = "Sort"

/**
 * 保证**筛选维度**首项有「全部」。
 *
 * 事实核对（2026-12-14 实测线上 `GET /v1/categories/1/filters`）：
 * 服务端 **不下发**「全部」——7 个维度首项都是真实值
 * （Area=美国 / Category=动作片 / Initial=A / Language=英语 / Plot=剧情 /
 *   Sort=热度优先 / Year=2027）。
 * 所以「全部」必须由客户端补，否则用户没法把某个条件清回「不限」。
 *
 * 但 **Sort（排序）不补**：排序是单选项、必有一个值，「全部」在那里没有意义，
 * 只会让人误以为可以「不排序」。
 *
 * 另外这里要**去重**：若某天服务端开始下发「全部」，不能再前置一次
 * （第一版就是无条件前置，得到 `[全部, 全部, 大陆]`，被既有用例挡住）。
 */
internal fun withAllOption(key: String, options: List<FilterTag>): List<FilterTag> {
    if (key.equals(KEY_SORT, ignoreCase = true)) return options
    val first = options.firstOrNull()
    val hasAll = first != null && (first.value.isEmpty() || first.name == "全部")
    return if (hasAll) options else listOf(ALL_FILTER_TAG) + options
}
