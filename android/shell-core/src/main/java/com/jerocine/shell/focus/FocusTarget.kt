package com.jerocine.shell.focus

/**
 * 焦点恢复的决策层（M6 Task 30）。纯逻辑，不依赖 Android 视图。
 *
 * 为什么要它：TV 端所有操作都靠遥控器，**焦点丢了就等于应用无响应**。
 * 但恢复逻辑又极易出错——回到列表顶部、恢复到已经消失的条目、恢复到空列表上。
 * 所以把「该回到哪个位置」这一层单独做成纯函数并钉住。
 */
enum class FocusReason {
    /** 原位置仍有效（同一稳定标识还在原位），直接回原位 */
    SAME_POSITION,
    /** 原位失效，但稳定标识仍在列表里（顺序变化 / 中间插入新内容）→ 跟随标识 */
    BY_STABLE_ID,
    /** 位置与标识都没有 → 回到第一项（TV 端不能「不设焦点」） */
    FIRST_ITEM,
}

/** 上一次离开时的焦点锚点：位置 + 该位置的稳定标识（业务 id）。 */
data class FocusAnchor(
    val position: Int?,
    val stableId: Long?,
    /**
     * 锚点项顶边相对列表可视区顶部的像素偏移（2026-12-12 item7）。
     *
     * 为什么必须有它：只按 position 恢复时只能用 `scrollToPosition`，那是把该项
     * **对齐到视口顶部**——即使回到同一部影片，整个可视区域也会跳到别处，用户看到的现象
     * 就是「从二级页返回后首页滚动位置总是不一样」。带上 offset 才能回到同一视觉位置。
     */
    val offset: Int = 0,
)

data class FocusResolution(
    val position: Int,
    val reason: FocusReason,
)

object FocusTarget {

    /**
     * @param anchor 离开时的锚点，可为 null（首次进入）
     * @param stableIds 当前列表每项的稳定标识（业务 id，如 mid）
     * @return 应恢复到的位置；**列表为空时返回 null**，调用方据此不请求焦点
     */
    fun resolve(anchor: FocusAnchor?, stableIds: List<Long>): FocusResolution? {
        if (stableIds.isEmpty()) return null
        if (anchor == null) return FocusResolution(0, FocusReason.FIRST_ITEM)

        val pos = anchor.position
        val id = anchor.stableId
        // 原位仍有效：位置在范围内，且该位置的标识与离开时一致（锚点无标识时只看位置）
        if (pos != null && pos in stableIds.indices) {
            val sameItem = id == null || stableIds[pos] == id
            if (sameItem) return FocusResolution(pos, FocusReason.SAME_POSITION)
        }
        // 原位失效（含位置还在但已换成别的条目）→ 跟随稳定标识
        if (id != null) {
            val idx = stableIds.indexOf(id)
            if (idx >= 0) return FocusResolution(idx, FocusReason.BY_STABLE_ID)
        }
        return FocusResolution(0, FocusReason.FIRST_ITEM)
    }
}
