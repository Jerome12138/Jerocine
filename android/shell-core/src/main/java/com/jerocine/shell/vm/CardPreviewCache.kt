package com.jerocine.shell.vm

import com.jerocine.shell.data.Card

/**
 * 「最近渲染过的卡片」缓存（2026-12-13，为详情页渐进式加载服务）。
 *
 * 为什么需要它：详情页首帧想立刻画出片名和封面，但入口五花八门
 * （首页面板、分类库、演员页、收藏、历史、热榜、相关推荐…），它们的
 * `onClick` 签名统一是 `(Long) -> Unit` —— 只有 mid。为了一个预览去改
 * 十几个 adapter 的签名，代价远大于收益。
 *
 * 于是：卡片在 [Item] 绑定时把自己的 name/cover 塞进来（它本来就拿着 Card），
 * 详情页按 mid 取回。取不到（例如外部 deep link）就返回 null，详情页退回整屏骨架 ——
 * 这条回退路径必须一直在，否则「没有预览就得白屏」。
 *
 * 容量取 200：首页 + 分类库一次滚屏也就百来张，200 足够覆盖「点完就看」的场景，
 * 又不会让长列表一直涨内存。淘汰用插入顺序（够用，不需要真正的 LRU 统计）。
 */
object CardPreviewCache {

    data class Preview(val name: String, val cover: String)

    private const val CAPACITY = 200

    // LinkedHashMap(accessOrder=false)：按插入顺序淘汰最旧的，O(1) 读写
    private val entries = object : LinkedHashMap<Long, Preview>(CAPACITY, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Preview>?): Boolean =
            size > CAPACITY
    }

    /** 卡片绑定时登记（mid 有效且有名字才登记，避免污染缓存） */
    fun remember(card: Card) {
        if (card.mid <= 0L || card.name.isBlank()) return
        synchronized(entries) { entries[card.mid] = Preview(card.name, card.cover) }
    }

    fun get(mid: Long): Preview? = synchronized(entries) { entries[mid] }

    fun clear() = synchronized(entries) { entries.clear() }
}