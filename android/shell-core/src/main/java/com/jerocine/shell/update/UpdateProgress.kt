package com.jerocine.shell.update

/**
 * 下载进度的纯计算（2026-12-15）。
 *
 * 抽出来的理由：进度是"看起来在不在干活"的唯一凭据，算错了比没有还糟
 * （比如 100% 了还在转、或者总大小未知时算出 300%）。
 *
 * 总大小可能未知（服务端不发 Content-Length，或走了 chunked）：那时**不显示百分比**，
 * 只显示已下载量 —— 不编造一个假比例。
 */
data class DownloadProgress(
    /** 已下载字节 */
    val downloaded: Long,
    /** 总字节；<=0 = 未知 */
    val total: Long,
) {
    val hasTotal: Boolean get() = total > 0

    /** 0..100；总大小未知时返回 -1（调用方据此显示不确定进度条）。 */
    val percent: Int
        get() {
            if (!hasTotal) return -1
            val p = (downloaded.toDouble() / total.toDouble() * 100).toInt()
            return p.coerceIn(0, 100)
        }

    /**
     * 进度文案。
     *
     * 未知总大小时**只给已下载量**（不给假百分比）；已知时给「百分比 + 已下载/总共」。
     */
    fun label(): String =
        if (hasTotal) {
            "$percent%  ${UpdatePrompt.formatSize(downloaded)} / ${UpdatePrompt.formatSize(total)}"
        } else {
            "已下载 ${UpdatePrompt.formatSize(downloaded)}"
        }
}
