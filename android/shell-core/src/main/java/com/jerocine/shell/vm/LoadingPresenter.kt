package com.jerocine.shell.vm

/**
 * 加载态的统一渲染决策（M6 Task 29 第二轮）。
 *
 * 规则只有一条、但必须一致：**骨架屏替代转圈，不叠加**。
 * 三处页面（分类库 / 详情 / 搜索）都从这里取位，页面里不再各写一套 if。
 * （Home 已内联同规则于 [HomeRender.skeletonVisible]，见 Task 29 第一轮。）
 */
data class LoadingRender(
    val progressVisible: Boolean,
    val skeletonVisible: Boolean,
)

object LoadingPresenter {

    fun present(loading: Boolean): LoadingRender =
        if (loading) LoadingRender(progressVisible = false, skeletonVisible = true)
        else LoadingRender(progressVisible = false, skeletonVisible = false)
}
