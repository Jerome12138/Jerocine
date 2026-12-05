package com.jerocine.shell.vm

/**
 * 首页（Home）三态渲染决策（M6 Task 28 第二轮）。纯函数，不依赖 Android，
 * 供 fragment 直接读取布尔位与文案——这样「错误态与空态文案不同」「空态无可重试入口」
 * 两条不变量可以通过单测钉死，而不是靠人工看界面。
 */
data class HomeRender(
    val progressVisible: Boolean,
    /** 骨架屏可见位：与 [progressVisible] **互斥**，骨架替代转圈而不是叠加（M6 Task 29）。 */
    val skeletonVisible: Boolean,
    val sectionsVisible: Boolean,
    val messageVisible: Boolean,
    val message: String,
    val retryVisible: Boolean,
)

object HomeStatePresenter {

    /** 真空数据文案（服务端确实为空）。 */
    const val TEXT_EMPTY = "暂无内容"
    /** 搜索/筛选无结果文案。 */
    const val TEXT_SEARCH_EMPTY = "没有符合条件的内容"
    /** 未登录文案。 */
    const val TEXT_NEED_LOGIN = "登录后可见"
    /** 加载失败文案（可重试）。与上面三条**必须不同**。 */
    const val TEXT_ERROR = "加载失败，请检查网络后重试"

    fun present(view: DataStateView, errorMessage: String? = null): HomeRender = when (view.state) {
        DataState.LOADING -> HomeRender(
            progressVisible = false,
            skeletonVisible = true,
            sectionsVisible = false,
            messageVisible = false,
            message = "",
            retryVisible = false,
        )
        DataState.ERROR -> HomeRender(
            progressVisible = false,
            skeletonVisible = false,
            sectionsVisible = false,
            messageVisible = true,
            message = if (errorMessage.isNullOrBlank()) TEXT_ERROR else "$TEXT_ERROR（$errorMessage）",
            retryVisible = true,
        )
        DataState.CONTENT -> HomeRender(
            progressVisible = false,
            skeletonVisible = false,
            sectionsVisible = true,
            messageVisible = false,
            message = "",
            retryVisible = false,
        )
        DataState.EMPTY -> HomeRender(
            progressVisible = false,
            skeletonVisible = false,
            sectionsVisible = false,
            messageVisible = true,
            message = when (view.reason) {
                EmptyReason.SEARCH_NO_RESULT -> TEXT_SEARCH_EMPTY
                EmptyReason.NOT_LOGGED_IN -> TEXT_NEED_LOGIN
                else -> TEXT_EMPTY
            },
            retryVisible = false,
        )
    }

    /** 首页无搜索/未登录门槛，统一按「真·无数据」判定。 */
    fun presentHome(loading: Boolean, error: Throwable?, itemCount: Int): HomeRender =
        present(DataStateResolver.resolve(loading, error, itemCount, loggedIn = true, isSearch = false), error?.message)
}
