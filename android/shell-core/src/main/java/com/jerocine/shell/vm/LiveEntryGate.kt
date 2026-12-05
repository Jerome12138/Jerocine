package com.jerocine.shell.vm

/**
 * 首页直播卡的显隐判定（M6 Task 32）。纯逻辑。
 *
 * 口径（重要）：**只有「明确知道没有直播」才隐藏**。
 * 接口失败/超时/还没问到 → 一律可见（fail-open）。理由：
 * 直播源接口挂掉不等于直播不可用，隐藏卡片会让用户以为功能被砍掉了，
 * 而这种「看起来功能没了」的困惑，比「点了之后发现列表空」更难解释。
 */
sealed interface LiveSourcesState {
    /** 还没发起过请求（首屏渲染早于请求返回） */
    data object NotRequested : LiveSourcesState

    /** 请求成功；count 为 0 表示站点确实没有直播源 */
    data class Ok(val count: Int) : LiveSourcesState

    /** 请求失败/超时 */
    data class Failed(val reason: String?) : LiveSourcesState
}

enum class LiveHiddenReason {
    /** 站点未开启直播（或明确返回空源列表） */
    SITE_DISABLED,
    /** 站点开了，但本机壳/设备不满足（如 Web 壳无原生播放） */
    DEVICE_UNSUPPORTED,
}

data class LiveEntryDecision(
    val visible: Boolean,
    val reason: LiveHiddenReason? = null,
)

object LiveEntryGate {

    fun decide(
        sources: LiveSourcesState,
        siteLiveEnabled: Boolean,
        deviceSupports: Boolean,
    ): LiveEntryDecision {
        if (!siteLiveEnabled) return LiveEntryDecision(false, LiveHiddenReason.SITE_DISABLED)
        if (!deviceSupports) return LiveEntryDecision(false, LiveHiddenReason.DEVICE_UNSUPPORTED)
        // 明确的成功但空源 = 站点确实没有直播
        if (sources is LiveSourcesState.Ok && sources.count <= 0) {
            return LiveEntryDecision(false, LiveHiddenReason.SITE_DISABLED)
        }
        // 失败/未请求 → fail-open
        return LiveEntryDecision(true)
    }
}
