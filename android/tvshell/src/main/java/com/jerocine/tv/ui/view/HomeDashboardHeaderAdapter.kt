package com.jerocine.tv.ui.view

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import com.jerocine.tv.R
import com.jerocine.player.ui.JcVisual
import com.jerocine.shell.data.Card
import com.jerocine.shell.vm.HeroCarousel
import com.jerocine.shell.vm.HeroTiming
import com.jerocine.shell.vm.LiveEntryGate
import com.jerocine.shell.vm.LiveSourcesState
import com.jerocine.shell.data.HistoryItem
import com.jerocine.shell.data.ServiceLocator

data class HomeHeaderContent(
    val hero: Card?,
    /** hero 轮播列表（最多 5 张）；默认空表示退回单张 hero */
    val heroes: List<Card> = emptyList(),
    val recent: List<HistoryItem>,
    val firstPid: Long,
    val loggedIn: Boolean,
    /** 直播源状态；默认 NotRequested → 按 fail-open 口径可见 */
    val liveSources: LiveSourcesState = LiveSourcesState.NotRequested,
)

private const val HERO_FADE_MS = 400L

class HomeDashboardHeaderAdapter(
    private val onPosterClick: (Long) -> Unit,
    private val onHistory: () -> Unit,
    /** 金刚区「收藏」卡（id 历史上叫 home_quick_history，实际语义是收藏 —— 见下方 click 绑定） */
    private val onFavorites: () -> Unit,
    private val onCategory: (Long) -> Unit,
    private val onLive: () -> Unit,
    private val onSearch: () -> Unit,
    private val onAccount: (Boolean) -> Unit,
    private val onSettings: () -> Unit,
) : RecyclerView.Adapter<HomeDashboardHeaderAdapter.ViewHolder>() {
    private var content: HomeHeaderContent? = null

    init {
        setHasStableIds(true)
    }

    fun submit(value: HomeHeaderContent) {
        val hadContent = content != null
        content = value
        if (hadContent) notifyItemChanged(0) else notifyItemInserted(0)
    }

    override fun getItemCount() = if (content == null) 0 else 1
    override fun getItemId(position: Int) = Long.MIN_VALUE

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_home_dashboard_header, parent, false)
        return ViewHolder(
            view,
            onPosterClick,
            onHistory,
            onFavorites,
            onCategory,
            onLive,
            onSearch,
            onAccount,
            onSettings,
        )
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        content?.let(holder::bind)
    }

    override fun onViewRecycled(holder: ViewHolder) = holder.recycle()

    /**
     * @param retry 失败时是否再试一轮（默认 true）。
     *
     * 冷启动时数据刚提交、ViewHolder 往往还没 layout 完，第一次 requestFocus 会落空；
     * 落空后系统会自己随便挑一个可聚焦元素（真机实测挑到了顶栏导航的「电影片」）。
     * 所以这里宁可多试两帧，也要把初始焦点抢到「头部第一个元素」上。
     */
    fun requestInitialFocus(outer: RecyclerView, retry: Boolean = true) {
        outer.scrollToPosition(0)
        outer.post {
            val holder = outer.findViewHolderForAdapterPosition(0) as? ViewHolder
            if (holder == null || !holder.requestInitialFocus()) {
                if (retry) outer.postDelayed({ requestInitialFocus(outer, retry = false) }, 120)
            }
        }
    }

    class ViewHolder(
        itemView: View,
        private val onPosterClick: (Long) -> Unit,
        onHistory: () -> Unit,
        private val onFavorites: () -> Unit,
        private val onCategory: (Long) -> Unit,
        onLive: () -> Unit,
        onSearch: () -> Unit,
        private val onAccount: (Boolean) -> Unit,
        onSettings: () -> Unit,
    ) : RecyclerView.ViewHolder(itemView) {
        private val recentPanel = itemView.findViewById<View>(R.id.home_recent_panel)
        private val recentList = itemView.findViewById<RecyclerView>(R.id.home_recent_list)
        private val recentAll = itemView.findViewById<View>(R.id.home_recent_all)
        private val recentAdapter = HomeRecentAdapter(onPosterClick)
        private val hero = itemView.findViewById<View>(R.id.home_hero)
        private val heroImage = itemView.findViewById<ImageView>(R.id.home_hero_image)
        private val heroImageBack = itemView.findViewById<ImageView>(R.id.home_hero_image_back)
        private val heroTitle = itemView.findViewById<TextView>(R.id.home_hero_title)
        private val heroMeta = itemView.findViewById<TextView>(R.id.home_hero_meta)
        private val favoritesCard = itemView.findViewById<JcQuickCard>(R.id.home_quick_history)
        private val category = itemView.findViewById<JcQuickCard>(R.id.home_quick_category)
        private val live = itemView.findViewById<JcQuickCard>(R.id.home_quick_live)
        private val search = itemView.findViewById<JcQuickCard>(R.id.home_quick_search)
        private val account = itemView.findViewById<JcQuickCard>(R.id.home_quick_account)
        private val settings = itemView.findViewById<JcQuickCard>(R.id.home_quick_settings)
        private var heroMid = 0L
        /** hero 轮播：索引走 HeroCarousel、计时走 HeroTiming，本类不另写判定 */
        private var heroItems: List<com.jerocine.shell.data.Card> = emptyList()
        private var heroIndex: Int? = null
        private var heroDeadlineMs = 0L
        private val heroHandler = android.os.Handler(android.os.Looper.getMainLooper())
        private val heroTick = object : Runnable {
            override fun run() {
                // 不可见即停：shouldStop 同时覆盖「页面不在前台」与「不足 2 张」
                if (HeroTiming.shouldStop(heroItems.size, inStoppedState = !hero.isShown)) return
                if (HeroTiming.isDue(System.currentTimeMillis(), heroDeadlineMs)) {
                    advanceHero(auto = true)
                }
                // 只补到 deadline 为止（手动切换会把它推到更后面，这里自然跟着变）
                val remaining = (heroDeadlineMs - System.currentTimeMillis()).coerceAtLeast(0L)
                if (!HeroTiming.shouldStop(heroItems.size, inStoppedState = !hero.isShown)) {
                    heroHandler.postDelayed(this, remaining)
                }
            }
        }
        private var firstPid = 0L
        private var loggedIn = false

        init {
            // hero 高度跟随左侧历史面板（2026-12-13 用户第 6 条）：
            // 行容器是 wrap_content，LinearLayout 里子级 match_parent 会测成 0，
            // 所以布局完成后按历史面板实测高同步一次，让两块始终等高。
            recentPanel.addOnLayoutChangeListener { v, _, top, _, bottom, _, _, _, _ ->
                val h = bottom - top
                if (h <= 0) return@addOnLayoutChangeListener
                if (hero.layoutParams?.height != h) {
                    hero.layoutParams = hero.layoutParams?.apply { height = h }
                }
            }
            recentList.layoutManager = BoundaryHorizontalLayoutManager(itemView.context)
            recentList.adapter = recentAdapter
            recentList.itemAnimator = null
            // ←/→ 手动切换 hero：手动后重新计时（advanceHero 内以「这一刻」为新起点）
            // 左右键切换轮播（2026-12-13）。原实现左右键**都调到 advanceHero**，
            // 向左也是前进，且永远不退出 —— 用户看到的「左到头时光标应该切到左边历史区」
            // 就落在这里：不能再往前时返回 false，让系统按默认焦点规则把焦点移到左侧。
            hero.setOnKeyListener { _, keyCode, event ->
                if (event.action != android.view.KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        advanceHero(auto = false)
                        true
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT -> {
                        val prev = HeroCarousel.prev(heroIndex, heroItems.size)
                        if (prev == null) {
                            // 已到第一张（或只有一张）：不消费，焦点交给左侧历史区
                            false
                        } else {
                            showHeroAt(prev, animate = true)
                            true
                        }
                    }
                    else -> false
                }
            }

            // 触摸左右滑动切换（同一份 prev/next 决策，不另写一套边界判断）
            hero.setOnTouchListener(object : android.view.View.OnTouchListener {
                private var downX = 0f
                private var downY = 0f
                override fun onTouch(v: android.view.View, e: android.view.MotionEvent): Boolean {
                    when (e.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> {
                            downX = e.x
                            downY = e.y
                        }
                        android.view.MotionEvent.ACTION_UP -> {
                            val dx = e.x - downX
                            val dy = e.y - downY
                            // 横向位移超过 48dp 且明显大于纵向 → 判为翻页手势
                            val threshold = v.resources.displayMetrics.density * 48f
                            if (kotlin.math.abs(dx) > threshold && kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                                if (dx < 0) {
                                    advanceHero(auto = false)
                                } else {
                                    HeroCarousel.prev(heroIndex, heroItems.size)?.let {
                                        showHeroAt(it, animate = true)
                                    }
                                }
                                return true
                            }
                        }
                    }
                    return false
                }
            })

            // 聚焦 hero 时暂停自动轮播（用户：选中后不能一直轮切）。
            // 失焦后重新计时，不是「继续从上次剩余时间跑」——避免刚离开就立刻翻页。
            hero.setOnFocusChangeListener { _, focused ->
                if (focused) stopHeroTimer() else restartHeroTimer()
            }

            // 圆角（2026-12-13 用户：hero 圆角没有了）。
            // 依赖 background 的 outline 在 API 23（投影仪）上取不稳 ——
            // 与影片卡同一个坑，这里也显式 setRoundRect，各 API 一致。
            hero.outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                    val r = view.resources.getDimension(R.dimen.jc_radius_xl)
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
            hero.clipToOutline = true
            // 金刚区内容：静态部分只 bind 一次；「我的」副标题在 bind() 里随登录态刷新。
            // 抽成组件后原先的 installTvFocusAnimation 已由 JcQuickCard 自己做，这里不再重复。
            favoritesCard.bind(R.drawable.ic_favorite, "收藏", "记录热爱")
            category.bind(R.drawable.ic_film, "分类", "剧/影/综/漫")
            live.bind(R.drawable.ic_live, "直播", "电视频道")
            search.bind(R.drawable.ic_search, "搜索", "找片更快")
            // 标题按登录态给，默认（未知登录态时）先按未登录显示「登录」更保守
            account.bind(R.drawable.ic_user, if (loggedIn) "我的" else "登录", "扫码登录")
            settings.bind(R.drawable.ic_settings, "设置", "画质 / 过滤")
            listOf(hero, recentAll).forEach { control ->
                control.installTvFocusAnimation()
            }
            hero.setOnClickListener { if (heroMid > 0) onPosterClick(heroMid) }
            // 这张卡的文案是「收藏」，点击必须进收藏页。
            // 原来绑的是 onHistory() —— 变量名沿用了「历史」，语义与文案不一致，
            // 用户点「收藏」被带去历史页（2026-12-13 反馈）。
            favoritesCard.setOnClickListener { onFavorites() }
            recentAll.setOnClickListener { onHistory() }
            category.setOnClickListener { if (firstPid > 0) onCategory(firstPid) }
            live.setOnClickListener { onLive() }
            search.setOnClickListener { onSearch() }
            account.setOnClickListener { onAccount(loggedIn) }
            settings.setOnClickListener { onSettings() }
        }

        fun bind(value: HomeHeaderContent) {
            recentPanel.isVisible = value.recent.isNotEmpty()
            recentAdapter.submitList(value.recent.take(3))
            firstPid = value.firstPid
            loggedIn = value.loggedIn
            category.isEnabled = value.firstPid > 0
            // 金刚区「我的」卡：未登录标题显示「登录」（用户要求），已登录才是「我的」。
            // 未登录副标题从「点击登录」改成「扫码登录」—— 标题已是「登录」，
            // 再写「点击登录」就是同义重复；登录入口实际就是二维码扫码。
            account.setTitle(if (value.loggedIn) "我的" else "登录")
            account.setSubtitle(if (value.loggedIn) "账号 · 退出" else "扫码登录")
            // 只改 visibility，不 add/remove（避免重新布局抖动）；且不 requestFocus（不抢焦点）
            live.isVisible = LiveEntryGate.decide(
                sources = value.liveSources,
                siteLiveEnabled = true,
                deviceSupports = true,
            ).visible

            heroItems = value.heroes.ifEmpty { listOfNotNull(value.hero) }
            heroIndex = HeroCarousel.afterDataChanged(heroItems.size)
            val card = value.hero
            hero.isVisible = card != null
            heroMid = card?.mid ?: 0L
            hero.tag = heroMid
            heroTitle.text = card?.name.orEmpty()
            heroMeta.text = card?.let {
                listOfNotNull(
                    it.year.takeIf { year -> year > 0 }?.toString(),
                    it.area.ifBlank { null },
                    it.cName.ifBlank { null },
                    it.remarks.ifBlank { null },
                ).joinToString(" · ")
            }.orEmpty()
            renderHero(card?.cover.orEmpty(), animate = false)
            restartHeroTimer()
        }

        /**
         * 切到指定索引。`animate=true` 时用双层 ImageView 做交叉淡入（400ms）；
         * 关闭系统动画时直接切换。焦点行为不受影响——hero 仍是一个整体可聚焦区域，
         * 进出 hero 区依然是一次上下键（多个 ImageView 都不 focusable，见布局）。
         */
        private fun renderHero(cover: String, animate: Boolean) {
            if (cover.isBlank()) {
                heroImage.setImageDrawable(null)
                heroImageBack.setImageDrawable(null)
                heroImage.alpha = 1f
                heroImageBack.alpha = 0f
                return
            }
            val duration = if (animate && JcVisual.systemAnimationOn()) HERO_FADE_MS else 0L
            if (duration <= 0L) {
                heroImage.loadTvBackdrop(cover)
                heroImage.alpha = 1f
                heroImageBack.alpha = 0f
                return
            }
            // 新图先画在背层，淡入到 1 后再把它换到前层，避免中间闪黑
            heroImageBack.loadTvBackdrop(cover)
            heroImageBack.animate().alpha(1f).setDuration(duration).withEndAction {
                heroImage.loadTvBackdrop(cover)
                heroImage.alpha = 1f
                heroImageBack.alpha = 0f
            }.start()
        }

        private fun advanceHero(auto: Boolean) {
            HeroCarousel.next(heroIndex, heroItems.size)?.let { showHeroAt(it, animate = true) }
        }

        /** 显示指定索引（左右切换与自动轮播共用；越界索引由 HeroCarousel 已归一，这里只兜底） */
        private fun showHeroAt(index: Int, animate: Boolean) {
            if (index !in heroItems.indices) return
            heroIndex = index
            val item = heroItems[index]
            heroMid = item.mid
            hero.tag = heroMid
            heroTitle.text = item.name
            heroMeta.text = heroMetaOf(item)
            renderHero(item.cover, animate = animate)
            // 计时一律以「这一刻」为起点：手动切换后重新计时，不会「刚切过去就被翻走」
            heroDeadlineMs = HeroTiming.nextDeadline(System.currentTimeMillis())
        }

        private fun restartHeroTimer() {
            heroHandler.removeCallbacks(heroTick)
            if (HeroTiming.shouldStop(heroItems.size, inStoppedState = !hero.isShown)) return
            heroDeadlineMs = HeroTiming.nextDeadline(System.currentTimeMillis())
            heroHandler.postDelayed(heroTick, HeroTiming.INTERVAL_MS)
        }

        private fun stopHeroTimer() {
            heroHandler.removeCallbacks(heroTick)
        }

        private fun heroMetaOf(card: com.jerocine.shell.data.Card): String = listOfNotNull(
            card.year.takeIf { year -> year > 0 }?.toString(),
            card.area.ifBlank { null },
            card.cName.ifBlank { null },
            card.remarks.ifBlank { null },
        ).joinToString(" · ")

        /**
         * 初始焦点：按**视觉顺序**取头部第一个可聚焦元素（2026-12-14）。
         *
         * 之前写死「hero 优先」，冷启动焦点落在右上角的 hero 上，而视觉开头是
         * 左上第一张近期历史卡（用户报「首页聚焦为什么不在最开头」）。
         * 现在交给 [FirstFocusableTarget] 深度优先找：有历史 → 第一张历史卡；
         * 没历史 → 该面板的「全部」按钮 → 再到 hero。
         *
         * 返回是否真的落到了某个元素上：false 表示布局还没完成，调用方应 post 重试。
         */
        fun requestInitialFocus(): Boolean {
            // 优先级（2026-12-14 实测校正）：**内容优先于小按钮**。
            // 第一版直接 `find(recentPanel)`，遍历先到标题行的「全部」按钮，焦点落在那儿 ——
            // 而视觉上的「开头」是左上第一张历史卡。所以这里显式按内容排。
            val target = FirstFocusableTarget.find(recentList)   // 1. 第一张历史卡
                ?: recentAll                                      // 2. 没历史时才退到「全部」
                ?: FirstFocusableTarget.find(hero)                // 3. 为你推荐
                ?: favoritesCard                                   // 4. 金刚区收藏卡
            return target.requestFocus()
        }

        fun recycle() {
            stopHeroTimer()
            heroImageBack.dispose()
            heroImageBack.setImageDrawable(null)
            heroImage.dispose()
            heroImage.setImageDrawable(null)
        }
    }
}
