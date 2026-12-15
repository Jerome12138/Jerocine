package com.jerocine.shell.vm

import com.jerocine.shell.data.Card
import com.jerocine.shell.data.CardPage

/**
 * 演员页一页数据 + 渲染位（M6 Task 34 第二轮）。纯逻辑，不依赖 Android、不发请求。
 *
 * 渲染位直接复用 Task 28 的 [ListStatePresenter]（空/错/内容同一套文案与重试位），
 * 不另造第二套状态口径。
 */
data class ActorPage(
    val items: List<Card>,
    val page: Int,
    /** 是否还有下一页；false 时「下一页」必须置灰，避免用户点到一个空列表 */
    val hasNext: Boolean,
    val render: ListRender,
)

object ActorPages {

    /** 空结果文案（演员页本质是筛选页，用「没有符合条件的内容」而不是「还没有记录」） */
    private const val EMPTY_TITLE = "没有找到这位演员参演的影片"
    private const val EMPTY_DESC = "换个筛选条件试试"

    fun fromSuccess(result: CardPage, requestedPage: Int, pageSize: Int): ActorPage {
        val items = result.list
        val meta = result.page
        val hasNext = when {
            // 服务端给了 pageCount 就信它（更准）
            meta.pageCount > 0 -> requestedPage < meta.pageCount
            // 没给：只有「本页拿满」才可能还有下一页
            else -> items.size >= pageSize
        }
        val render = ListStatePresenter.search(
            loading = false,
            error = null,
            itemCount = items.size,
            emptyTitle = EMPTY_TITLE,
            emptyDesc = EMPTY_DESC,
        )
        return ActorPage(items = items, page = requestedPage, hasNext = hasNext, render = render)
    }

    fun fromFailure(error: Throwable, requestedPage: Int): ActorPage = ActorPage(
        items = emptyList(),
        page = requestedPage,
        hasNext = false,
        render = ListStatePresenter.search(
            loading = false,
            error = error,
            itemCount = 0,
            emptyTitle = EMPTY_TITLE,
            emptyDesc = EMPTY_DESC,
        ),
    )

    fun loading(): ListRender = ListStatePresenter.search(true, null, 0, EMPTY_TITLE, EMPTY_DESC)
}
