package com.jerocine.shell.vm

/**
 * 空态 / 错误态的统一判定（M6 Task 28）。纯函数，不依赖 Android。
 *
 * 铁律：**「无数据」与「加载失败」必须能区分**。
 * 若把两者都渲染成「暂无内容」，用户会把网络故障当成片子下架，
 * 反过来也会把真空数据当成故障反复重试。
 */
enum class DataState { LOADING, CONTENT, EMPTY, ERROR }

/** 空态的具体原因（供 UI 选文案与动作）。 */
enum class EmptyReason {
    /** 真·没有数据（服务端确实为空） */
    NO_DATA,
    /** 搜索/筛选无结果 */
    SEARCH_NO_RESULT,
    /** 未登录（这类页面需要登录才有内容） */
    NOT_LOGGED_IN,
}

data class DataStateView(
    val state: DataState,
    val reason: EmptyReason? = null,
    /** ERROR 时可重试；EMPTY 不该出现重试按钮 */
    val retryable: Boolean = false,
)

object DataStateResolver {

    /**
     * 判定顺序（自上而下，先命中先返回）：
     * 1. 加载中 → LOADING
     * 2. 有异常 → ERROR（可重试）——**即使同时 items 为空也不降级成 EMPTY**
     * 3. 有内容 → CONTENT
     * 4. 否则 EMPTY：未登录优先，其次搜索无结果，最后真·无数据
     */
    fun resolve(
        loading: Boolean,
        error: Throwable?,
        itemCount: Int,
        loggedIn: Boolean,
        isSearch: Boolean,
    ): DataStateView {
        if (loading) return DataStateView(DataState.LOADING)
        if (error != null) return DataStateView(DataState.ERROR, retryable = true)
        if (itemCount > 0) return DataStateView(DataState.CONTENT)
        val reason = when {
            !loggedIn -> EmptyReason.NOT_LOGGED_IN
            isSearch -> EmptyReason.SEARCH_NO_RESULT
            else -> EmptyReason.NO_DATA
        }
        return DataStateView(DataState.EMPTY, reason = reason, retryable = false)
    }
}
