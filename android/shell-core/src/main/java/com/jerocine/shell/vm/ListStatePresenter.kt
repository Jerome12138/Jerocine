package com.jerocine.shell.vm

/**
 * 列表类页面（Search / History）的空态与错误态渲染决策（M6 Task 28 第三轮）。
 * 纯函数，沿用 Home 的三条原则：
 * 1. 错误文案与空态文案必须不同；
 * 2. 错误态可重试、空态不出现重试入口；
 * 3. 空态的「下一步」只在确实有出路时才给（未登录 → 导向登录）。
 */
enum class EmptyAction {
    /** 什么都不给，只显示文案 */
    NONE,
    /** 可重试（仅错误态） */
    RETRY,
    /** 导向登录（未登录且无内容） */
    LOGIN,
}

data class ListRender(
    val listVisible: Boolean,
    /** 加载态：骨架与转圈互斥，由 [LoadingPresenter] 统一给值（M6 Task 29 第二轮）。 */
    val skeletonVisible: Boolean,
    val messageVisible: Boolean,
    val message: String,
    val action: EmptyAction,
)

object ListStatePresenter {

    const val TEXT_SEARCH_ERROR = "搜索失败，请检查网络后重试"
    const val TEXT_HISTORY_EMPTY = "还没有观看记录"
    const val TEXT_HISTORY_NEED_LOGIN = "还没有观看记录 · 登录后可同步云端记录"

    /** 搜索页：错误 → 可重试；无结果 → 只给文案，不给重试。 */
    fun search(
        loading: Boolean,
        error: Throwable?,
        itemCount: Int,
        emptyTitle: String,
        emptyDesc: String,
    ): ListRender {
        if (loading) {
            return ListRender(
                listVisible = false,
                skeletonVisible = LoadingPresenter.present(true).skeletonVisible,
                messageVisible = false,
                message = "",
                action = EmptyAction.NONE,
            )
        }
        if (error != null) {
            val msg = if (error.message.isNullOrBlank()) TEXT_SEARCH_ERROR else "$TEXT_SEARCH_ERROR（${error.message}）"
            return ListRender(listVisible = false, skeletonVisible = false, messageVisible = true, message = msg, action = EmptyAction.RETRY)
        }
        if (itemCount > 0) return ListRender(listVisible = true, skeletonVisible = false, messageVisible = false, message = "", action = EmptyAction.NONE)
        val msg = if (emptyDesc.isBlank()) emptyTitle else "$emptyTitle\n$emptyDesc"
        return ListRender(listVisible = false, skeletonVisible = false, messageVisible = true, message = msg, action = EmptyAction.NONE)
    }

    /**
     * 历史页：纯本地读取，无网络错误态；未登录且无记录 → 导向登录（不是重试）。
     * `hasLiveEntry` 为真时不算「没有记录」。
     */
    fun history(itemCount: Int, hasLiveEntry: Boolean, loggedIn: Boolean): ListRender {
        if (itemCount > 0 || hasLiveEntry) {
            return ListRender(listVisible = itemCount > 0, skeletonVisible = false, messageVisible = false, message = "", action = EmptyAction.NONE)
        }
        return if (loggedIn) {
            ListRender(listVisible = false, skeletonVisible = false, messageVisible = true, message = TEXT_HISTORY_EMPTY, action = EmptyAction.NONE)
        } else {
            ListRender(listVisible = false, skeletonVisible = false, messageVisible = true, message = TEXT_HISTORY_NEED_LOGIN, action = EmptyAction.LOGIN)
        }
    }
}
