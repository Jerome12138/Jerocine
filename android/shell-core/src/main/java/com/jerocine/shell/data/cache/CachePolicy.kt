package com.jerocine.shell.data.cache

/**
 * 缓存 TTL 常量集中定义（M5 Task 27 Step 3）。**单位：毫秒**。
 * 不要在各仓储里再写数字，统一引用这里。
 */
object CachePolicy {
    /** 首页、分类等列表型读：60 秒。 */
    const val HOME_TTL_MS: Long = 60_000L

    /** 影片详情：5 分钟（对齐网页 SWR）。 */
    const val DETAIL_TTL_MS: Long = 5 * 60_000L

    /** 列表检索结果：同会话短期 20 秒。 */
    const val LIST_TTL_MS: Long = 20_000L

    /** 用户私有数据（历史/收藏）：30 秒上限，且写后立即失效（不能只靠 TTL）。 */
    const val USER_TTL_MS: Long = 30_000L

    /** 直播频道列表：60 秒（公开稳态）。 */
    const val LIVE_CHANNEL_TTL_MS: Long = 60_000L

    /** 节目单：15 秒（按时间推进变化快，必须短于频道列表，且不同 key）。 */
    const val LIVE_EPG_TTL_MS: Long = 15_000L
}
