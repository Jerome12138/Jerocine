package com.jerocine.shell.vm

import com.jerocine.shell.data.Card
import com.jerocine.shell.data.CardPage

/** 热榜一页数据 + 渲染位（M6 Task 35）。与 [ActorPages] 同口径：渲染位来自 [ListStatePresenter]。 */
data class HotBoardPage(
    val items: List<Card>,
    val page: Int,
    val hasNext: Boolean,
    val render: ListRender,
)

object HotBoardPages {

    private const val EMPTY_TITLE = "这个筛选条件下暂无影片"
    private const val EMPTY_DESC = "换个榜单或放宽年份/地区试试"

    fun fromSuccess(result: CardPage, requestedPage: Int, pageSize: Int): HotBoardPage {
        val items = result.list
        val meta = result.page
        val hasNext = when {
            meta.pageCount > 0 -> requestedPage < meta.pageCount
            // 没拿满就不可能有下一页：避免用户点下一页看到一个空列表
            else -> items.size >= pageSize
        }
        return HotBoardPage(
            items = items,
            page = requestedPage,
            hasNext = hasNext,
            render = ListStatePresenter.search(
                loading = false,
                error = null,
                itemCount = items.size,
                emptyTitle = EMPTY_TITLE,
                emptyDesc = EMPTY_DESC,
            ),
        )
    }

    fun fromFailure(error: Throwable, requestedPage: Int): HotBoardPage = HotBoardPage(
        items = emptyList(),
        page = requestedPage,
        hasNext = false,
        render = ListStatePresenter.search(false, error, 0, EMPTY_TITLE, EMPTY_DESC),
    )
}
