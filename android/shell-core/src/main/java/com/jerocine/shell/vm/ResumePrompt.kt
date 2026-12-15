package com.jerocine.shell.vm

/**
 * 冷启动「继续观看」提示（2026-12-14）。
 *
 * 背景：这个提示**原本是 web 壳实现的**（web `App.vue` 的 `maybePromptResume`：
 * 「仅原生 APK、每次冷启动一次、取最近一条观看历史、弹『继续观看 / 取消』」）。
 * 迁到单原生壳时整段没搬过来 —— 所以用户在原生壳里看不到这个弹窗。
 *
 * 这里只做**判定与文案**（纯逻辑、可测）；弹窗与跳转在壳层。
 * 判定与 web 逐条对齐：
 * - 每次冷启动只提示一次（web 用 sessionStorage 去重；端侧用「进程内已提示过」标记）
 * - 没有历史 → 不提示（不编造「上次看到」）
 * - 最近一条缺 mid 或片名 → 不提示（宁可没有，也不要弹一个点不了的空提示）
 */
object ResumePrompt {

    /** 弹窗内容：标题 + 正文（正文逐字对齐 web：`上次看到《片名》第 N 集, 是否继续?`） */
    data class Content(val title: String, val desc: String, val mid: Long)

    const val TITLE = "继续观看"

    /**
     * @param interval 已经提示过就别再提（web 的 sessionStorage 去重等价物）
     */
    class Once {
        private var prompted = false

        /** 本次进程内是否已经提示过 */
        fun alreadyPrompted(): Boolean = prompted

        fun markPrompted() {
            prompted = true
        }
    }

    /**
     * @param name 片名（空 = 不提示）
     * @param mid 影片 id（<=0 = 不提示）
     * @param episodeLabel 集名（如「第 12 集」）；空则回退「第 N 集」
     * @param episodeIndex 0 起的集下标（episodeLabel 为空时用）
     * @param once 去重标记
     * @return null 表示不该提示
     */
    fun plan(
        name: String,
        mid: Long,
        episodeLabel: String,
        episodeIndex: Int,
        once: Once,
    ): Content? {
        if (once.alreadyPrompted()) return null
        val title = name.trim()
        if (title.isEmpty() || mid <= 0) return null
        val ep = episodeLabel.trim().ifBlank { "第 ${episodeIndex.coerceAtLeast(0) + 1} 集" }
        return Content(
            title = TITLE,
            desc = "上次看到《$title》$ep, 是否继续?",
            mid = mid,
        )
    }
}