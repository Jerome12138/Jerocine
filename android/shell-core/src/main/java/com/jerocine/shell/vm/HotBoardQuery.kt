package com.jerocine.shell.vm

/**
 * 热榜筛选 → `GET /hotboard` 查询参数（M6 Task 35）。纯逻辑，不发请求。
 *
 * **跨端对齐（重要）**：web 端在 `HotBoardView.vue:84` 显式传 `sort: params.value.Sort || 'hot'`，
 * 也就是说「默认热度」是靠**客户端显式传参**实现的，服务端默认并不是 hot（其默认是按位次 rank）。
 * 所以安卓侧不能省略 sort——省了就会静默变成榜位序，与 web 与规格都不一致。
 *
 * [sortOrDefault] 是**唯一的缺省点**：调用方一律经它取 sort，不要各自写 `?: "hot"`——
 * 后者在新增入口漏写时会静默退回榜位序，这正是 web 当初踩过的坑。
 */
object HotBoardQuery {

    /** 与分类库/演员页一致的页大小 */
    const val PAGE_SIZE = 24

    const val SORT_RANK = "rank"
    const val SORT_HOT = "hot"
    const val SORT_SCORE = "score"
    const val SORT_LATEST = "latest"

    private val ALL_SORTS = listOf(SORT_RANK, SORT_HOT, SORT_SCORE, SORT_LATEST)
    private val SORTS_WITHOUT_RANK = listOf(SORT_HOT, SORT_SCORE, SORT_LATEST)

    /**
     * sort 的**唯一**缺省点。
     *
     * - 未指定（或全空白）→ [SORT_HOT]
     * - 全部榜单（board 为空）时 **rank 不成立** → 回落 [SORT_HOT]
     *   （`rank` 是「榜内位次」，没有具体榜单就没有位次可排）
     * - 其余显式值原样保留
     */
    fun sortOrDefault(board: String?, sort: String?): String {
        val explicit = sort?.trim().orEmpty()
        val boardIsAll = board?.trim().isNullOrEmpty()
        if (explicit.isEmpty()) return SORT_HOT
        if (boardIsAll && explicit == SORT_RANK) return SORT_HOT
        if (explicit !in ALL_SORTS) return SORT_HOT
        return explicit
    }

    /** 当前榜单下可选的排序项（全部榜单时不出现「榜位」） */
    fun sortOptionsFor(board: String?): List<String> =
        if (board?.trim().isNullOrEmpty()) SORTS_WITHOUT_RANK else ALL_SORTS

    fun of(
        board: String? = null,
        pid: Long? = null,
        year: Int? = null,
        area: String? = null,
        language: String? = null,
        sort: String? = null,
        page: Int = 1,
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        board?.trim()?.takeIf { it.isNotEmpty() }?.let { out["board"] = it }
        pid?.takeIf { it > 0 }?.let { out["pid"] = it.toString() }
        year?.takeIf { it > 0 }?.let { out["year"] = it.toString() }
        area?.trim()?.takeIf { it.isNotEmpty() }?.let { out["area"] = it }
        language?.trim()?.takeIf { it.isNotEmpty() }?.let { out["language"] = it }
        out["sort"] = sortOrDefault(board, sort)
        out["page"] = (if (page <= 0) 1 else page).toString()
        out["size"] = PAGE_SIZE.toString()
        return out
    }
}
