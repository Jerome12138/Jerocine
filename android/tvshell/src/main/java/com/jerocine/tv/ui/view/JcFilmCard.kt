package com.jerocine.tv.ui.view

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import coil.dispose
import com.jerocine.shell.data.Card
import com.jerocine.shell.vm.PosterMetrics
import com.jerocine.tv.R

/**
 * 影片卡组件（2026-12-12 抽离）。
 *
 * 抽它的原因：此前「卡片」是散着四处实现的 —— `item_poster.xml` 布局、
 * `PosterAdapter.ViewHolder` 的绑定、`PosterAdapter.applyItemSizing` 的尺寸推导、
 * 以及 `CategoryAdapter` 里**复制了一份**的列宽反算。任何页面想用卡片都得抄一遍，
 * 抄出来的必然漂移（分类库就因此长期用着另一套 `item_category_poster`）。
 *
 * 现在只有这一处：
 * - [bind] 负责数据 → 视图（含三处角标的显示规则）
 * - [setColumnWidth] 负责尺寸（列宽 → 封面 3:4 → 卡片整高，全部来自 [PosterMetrics]）
 * - 点击/焦点动画自带，调用方只需 [onCardClick]
 *
 * 尺寸口径与 web `.jc-film-card` 一一对应，值全部来自 dimens 的令牌段。
 */
class JcFilmCard @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : android.widget.FrameLayout(context, attrs, defStyleAttr) {

    private val posterFrame: android.widget.FrameLayout
    private val cover: PosterRatioImageView
    private val hot: TextView
    private val score: TextView
    private val epinfo: TextView
    private val title: TextView
    /** 图下白字片名（未选中显示） */
    private val titlePlain: TextView
    private var infoPanel: android.view.View? = null
    private val meta: TextView
    private val progress: android.widget.ProgressBar
    private val epScrim: android.view.View
    private val deleteButton: android.widget.ImageButton

    /** 点击回调；不设则卡片不可点（例如纯展示场景） */
    var onCardClick: ((Long) -> Unit)? = null

    /** 删除回调：只有 [setDeleteVisible] 为 true 时按钮才显示（历史页管理模式） */
    var onDeleteClick: ((Long) -> Unit)? = null

    private var mid: Long = 0
    /** 当前列宽（px）；0 = 还没被 setColumnWidth 设置过（此时不裁剪角标） */
    private var columnWidthPx: Int = 0

    init {
        // 根用 FrameLayout 而不是 LinearLayout：白框走 foreground，
        // 而 View.setForeground 需要 API 23（minSdk 21 会被 NewApi 门禁拦下）；
        // FrameLayout 的 foreground 从 API 1 就支持，用它做卡片根最省事。
        // 纵向排布由 view_film_card.xml 里那层 LinearLayout 负责。
        clipChildren = false
        // 卡片内距、背景、可聚焦性都在这里统一，调用方不再各自写一份
        // 上/左/右 同一档，下内边距单独一档（文字末行下方要比其它三边多一点呼吸感）
        // 内边距四边同值（2026-12-12 用户：历史卡/分类卡「底部内边距也太多」）。
        // 原来下边单独用一个更大的值，卡片里就会出现「下面比上面空」的观感。
        // padding = 0：白框要贴着图片边缘（用户第 5 条「白边与图片不留间隙」）。
        // 卡片之间的间距由 CardGapDecoration 单独负责，不再依赖卡片内距。
        setPadding(0, 0, 0, 0)
        // **不要灰色背景**（用户第 1 条）：卡片就是「海报 + 压在图上的一块白底信息」，
        // 外面再套一层灰底会让两块之间出现第三种颜色，也把聚焦白框挤到灰底外沿。
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        // 白框画在 foreground：包住「图片 + 白底信息块」整体成一个圆角矩形（用户明确要求）
        // 显式调 FrameLayout 自己的 setForeground（API 1 起就有）。
        // 用 Kotlin 的 `foreground =` 合成属性会被解析到 View.setForeground（API 23），
        // 触发 NewApi 门禁 —— 而这里要的正是 FrameLayout 那个老方法。
        setForeground(ContextCompat.getDrawable(context, R.drawable.jc_film_card_focus_ring))
        isClickable = true
        isFocusable = true

        LayoutInflater.from(context).inflate(R.layout.view_film_card, this, true)

        posterFrame = findViewById(R.id.film_card_poster)
        cover = findViewById(R.id.film_card_cover)
        hot = findViewById(R.id.film_card_hot)
        score = findViewById(R.id.film_card_score)
        epinfo = findViewById(R.id.film_card_epinfo)
        title = findViewById(R.id.film_card_title)
        titlePlain = findViewById(R.id.film_card_title_plain)
        infoPanel = findViewById(R.id.film_card_info)
        meta = findViewById(R.id.film_card_meta)
        progress = findViewById(R.id.film_card_progress)
        epScrim = findViewById(R.id.film_card_ep_scrim)
        deleteButton = findViewById(R.id.film_card_delete)

        // 焦点视觉与描述显隐必须同一个监听器：installTvCardFocusAnimation 内部
        // setOnFocusChangeListener 会覆盖先前设置的，分开装必有一个失效。
        setOnFocusChangeListener { _, focused ->
            val motion = com.jerocine.player.ui.JcVisual.focusMotionFor(
                com.jerocine.player.ui.JcVisual.currentMotionMode(),
            )
            // **整卡缩放**（用户第 1 条：白边要包住「图片 + 白底块」成一个圆角矩形）。
            // 上一版只缩放海报，白框包不住压在图上的信息块。整卡缩放时白底块同步变宽，
            // 文字相对白底块的比例不变，不会因此显示不下。
            val scale = if (focused) CARD_FOCUS_SCALE else 1f
            animate().cancel()
            animate()
                .scaleX(scale).scaleY(scale)
                .setDuration(motion.durationMs).start()
            // 抬高层级：放大后要压在邻居之上（相邻卡片默认按 child 索引绘制，会盖住它）
            translationZ = if (focused) 8f else 0f
            // 选中才加白底块（用户第 5 条）：未选中只有海报 + 图下白字片名；
            // 选中后白底块浮出，压住海报下沿并盖住片名行。
            // 卡片高度由 titlePlain 那行撑住，所以切换前后高度不变，列表不会跳。
            infoPanel?.visibility = if (focused) android.view.View.VISIBLE else android.view.View.GONE
            titlePlain.visibility = if (focused) android.view.View.INVISIBLE else android.view.View.VISIBLE
            // 同样要判空：没有描述时不显示那一行（否则白底块空一块）
            meta.visibility = if (focused && meta.text.isNotBlank()) {
                android.view.View.VISIBLE
            } else {
                android.view.View.GONE
            }
        }
        // 圆角裁切显式给 outline provider：不依赖 background 的 outline 实现。
        // 投影仪（API 23 / LITE 档）上之前用 background outline 画圆角不稳，
        // 影片图出现「没圆角」—— 这里直接 setRoundRect，各 API 一致。
        posterFrame.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                val r = dimen(R.dimen.jc_panel_radius).toFloat()
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
        posterFrame.clipToOutline = true
        setOnClickListener { onCardClick?.invoke(mid) }
        deleteButton.setOnClickListener { onDeleteClick?.invoke(mid) }
    }

    /**
     * 绑定一条影片数据。
     *
     * 显示规则严格照 web FilmCard：
     * - 热度榜位：`hotRank > 0` 才显示（后端榜单刷新任务标过才有）
     * - 评分：`dbScore > 0` 才显示
     * - 集数条：`remarks` 非空才显示
     * 副信息用「年份 · 地区」（remarks 已经移到封面底部，不在副信息里重复）。
     */
    fun bind(
        card: Card,
        /** 观看进度 0..1；> 0 时在封面底部显示进度条（历史/续播场景） */
        progressFraction: Float = 0f,
        /** 非 null 时覆盖封面底部的集数条（历史卡用「看到 第 N 集」） */
        epText: String? = null,
        /** 非 null 时覆盖副信息（历史卡用「多久之前」，而非年份·地区） */
        metaText: String? = null,
    ) {
        mid = card.mid
        // 登记 name/cover，供详情页渐进式加载首帧使用（见 CardPreviewCache 头注释）
        com.jerocine.shell.vm.CardPreviewCache.remember(card)
        tag = card.mid
        contentDescription = card.name

        title.text = card.name
        titlePlain.text = card.name
        // 副信息为空时**整行隐藏**：web TV 的历史卡只有「海报 + 片名」，
        // 我们多留一行空 meta 会让卡片底部凭空多出 18dp（用户反馈「历史卡片内部底间距太高」）。
        val metaValue = metaText ?: listOfNotNull(
            card.year.takeIf { it > 0 }?.toString(),
            card.area.ifBlank { null },
        ).joinToString(" · ")
        meta.text = metaValue
        // **描述为空时整行 GONE**（2026-12-13 用户：放大时没有描述项，白底别留一大片空白）。
        // 原来只要 meta 非 null 就无条件 VISIBLE —— 历史卡传的是空串，于是留了一条**空行**：
        // 既占 16dp 高度，又让白底块看起来一大块空。现在空串/空白一律按「没有描述」处理，
        // 白底块高度随之自适应（info 是 wrap_content）。
        val hasMeta = metaValue.isNotBlank()
        meta.visibility = if (isFocused && hasMeta) android.view.View.VISIBLE else android.view.View.GONE
        titlePlain.visibility = if (isFocused) android.view.View.INVISIBLE else android.view.View.VISIBLE
        infoPanel?.visibility = if (isFocused) android.view.View.VISIBLE else android.view.View.GONE

        // 热度榜位：图标 + No.N（与评分同一套图标位，光学重量才一致）
        //
        // 用户口径（2026-12-12）：**展示不下就整个不显示**。
        // 早先为了在 95dp 窄卡上塞进两个角标，把文案退化成裸数字（"3"），
        // 但那会被读成评分或集数 —— 语义是错的。改成：完整 "No.N" 放得下才显示，
        // 放不下宁可不显示这个角标。
        // 文案用「短榜名 + 位次」（web 口径：电影 No.1）而不是裸的 No.N ——
        // 裸数字分不清是哪个榜，用户第 8 条反馈过。短名映射在 HotBoardLabels（有用例）。
        val hotText = com.jerocine.shell.vm.HotBoardLabels.cardText(card.hotRank, card.hotBoard)
        val hasHot = hotText.isNotEmpty() && hotBadgeFits(card.dbScore > 0.0, hotText)
        hot.isVisible = hasHot
        if (hasHot) {
            hot.text = hotText
            // 榜位文案已是「电影 No.1」这种短名+位次（2026-12-13 第 7 条）：
            // 文字本身就点明了榜单，再叠火焰图标只会把已在窄卡上吃紧的宽度挤爆，
            // 所以这里**不再挂图标**（清空 drawable，复用回收时也不会残留上一次的图标）。
            hot.setCompoundDrawablesRelative(null, null, null, null)
        }

        val hasScore = card.dbScore > 0.0
        score.isVisible = hasScore
        if (hasScore) {
            score.text = formatScore(card.dbScore)
            score.setCompoundDrawablesRelative(tintedIcon(R.drawable.jc_ic_star, score), null, null, null)
        }

        // 集数条：epText 优先（历史卡给「看到 第 N 集」），否则用 remarks（「更新至 20 集」）
        val ep = (epText ?: card.remarks).trim()
        epinfo.isVisible = ep.isNotEmpty()
        // 压暗层与集号条同显隐：没有集号时不该在封面底部留一块黑影
        epScrim.isVisible = ep.isNotEmpty()
        if (ep.isNotEmpty()) epinfo.text = ep

        // 观看进度条：只有 >0 才显示，没有进度时不占位
        progress.isVisible = progressFraction > 0f
        if (progressFraction > 0f) {
            progress.progress = (progressFraction.coerceIn(0f, 1f) * 1000).toInt()
        }

        cover.loadTvPoster(card.cover, card.name)

        // 焦点在卡片上时（复用后被重新绑定的场景）保持放大态。缩放对象是整卡。
        resetTvFocusAnimation()
        val focused = isFocused
        scaleX = if (focused) CARD_FOCUS_SCALE else 1f
        scaleY = if (focused) CARD_FOCUS_SCALE else 1f
        translationZ = if (focused) 8f else 0f
        // 绑定时同步选中态视觉，避免复用后残留上一次的状态
        meta.visibility = if (focused && meta.text.isNotBlank()) {
            android.view.View.VISIBLE
        } else {
            android.view.View.GONE
        }
        titlePlain.visibility = if (focused) android.view.View.INVISIBLE else android.view.View.VISIBLE
        infoPanel?.visibility = if (focused) android.view.View.VISIBLE else android.view.View.GONE
    }

    /**
     * 按列宽设置自身尺寸：宽 = 列宽，封面高按 3:4 反算。
     *
     * 传 0 表示「沿用 XML/父容器给的尺寸」（详情页相关推荐那种固定宽横向行）。
     */
    fun setColumnWidth(widthPx: Int) {
        if (widthPx <= 0) return
        columnWidthPx = widthPx
        val lp = layoutParams
        if (lp != null && lp.width != widthPx) {
            lp.width = widthPx
            layoutParams = lp
        }
        val coverH = PosterMetrics.coverHeightPx(widthPx)
        if (coverH <= 0) return
        val clp = cover.layoutParams ?: return
        if (clp.width != LayoutParams.MATCH_PARENT || clp.height != coverH) {
            clp.width = LayoutParams.MATCH_PARENT
            clp.height = coverH
            cover.layoutParams = clp
        }
    }

    /** 管理模式下显示删除按钮（默认隐藏，不占浏览空间） */
    fun setDeleteVisible(visible: Boolean) {
        deleteButton.isVisible = visible
    }

    /**
     * 用资源图替代网络封面（历史页的「直播」虚拟条目没有海报，用的是本地图标）。
     * 与 [bind] 的 loadTvPoster 互斥：调用本方法后不加载网络图。
     */
    fun setCoverResource(resId: Int) {
        cover.dispose()
        cover.setImageResource(resId)
    }

    /** 回收：断开图片请求，避免复用串图 */
    fun recycle() {
        cover.dispose()
        cover.setImageDrawable(null)
    }

    /**
     * 热度角标在当前列宽下是否放得下（放不下则整个不绘制）。
     *
     * 判据：热量角标宽 + 评分角标宽 + 两者之间的最小间隙 <= 卡片内宽。
     * 用 Paint 实测两段文案宽度（"No.99" 取两位名次的上界），不靠常数猜。
     * 返回 false 时不显示热度角标 —— 宁可缺，也不要长出会被误读的裸数字。
     */
    /**
     * 角标是否放得下。`hotSample` 传**实际要显示的文案**而不是固定的 "No.99"：
     * 文案随榜名长短变化（「电影 No.1」比「No.1」宽近一倍），用固定样本会把
     * 「其实放不下」误判成放得下，真机上就被截断成「电影 No....」。
     */
    private fun hotBadgeFits(showScore: Boolean, hotSample: String): Boolean {
        if (columnWidthPx <= 0) return true
        val inner = columnWidthPx -
            dimen(R.dimen.jc_poster_card_padding) * 2 -
            dimen(R.dimen.jc_badge_inset) * 2
        if (inner <= 0) return false
        val hotW = badgeWidth(hot, hotSample, iconRes = 0)
        val scoreW = if (showScore) badgeWidth(score, "8.6", R.drawable.jc_ic_star) else 0
        // 两个角标之间必须留间隙：左上的热度向右长、右上的评分向左长，
        // 不扣间隙时刚好等宽就会被判「放得下」，真机上两颗角标紧贴成一块，
        // 看着像一个大角标（截图里「热榜 No.3★ 8.1」就是这么拼出来的）。
        val gap = if (showScore) dimen(R.dimen.jc_space_1) else 0
        return hotW + scoreW + gap <= inner
    }

    /** 角标宽度估算：左右内距 + 图标 + 图文间距 + 文本宽 */
    private fun badgeWidth(host: android.widget.TextView, sample: String, iconRes: Int): Int {
        // iconRes = 0 表示该角标不带图标（热度榜位 2026-12-13 起不挂火焰图标）：
        // 不带图标时既不加图标宽，也不加「图标↔文字」间距，否则会高估宽度把其实放得下的角标误判为放不下。
        if (iconRes == 0) {
            val text = host.paint.measureText(sample).toInt()
            @Suppress("DEPRECATION")
            val padding = host.paddingLeft + host.paddingRight
            return padding + text
        }
        val icon = (host.textSize * ICON_EM_RATIO).toInt()
        val text = host.paint.measureText(sample).toInt()
        @Suppress("DEPRECATION")
        val padding = host.paddingLeft + host.paddingRight
        return padding + icon + dimen(R.dimen.jc_badge_drawable_padding) + text
    }

    /** 图标尺寸 = 字号（web 的 `width:1em`），颜色跟文字一致的角标金色 */
    /**
     * 角标图标：边长跟随传入控件的 textSize。
     *
     * 取 0.85 倍而不是 1.0：字体的 textSize 是行高口径，包含上下留白；
     * 图标若取 1.0 会比字形更粗壮，与文字抢视觉（早先 1em 的实测结论）。
     */
    private fun tintedIcon(resId: Int, host: android.widget.TextView, colorRes: Int = R.color.jc_tv_gold) =
        ContextCompat.getDrawable(context, resId)?.mutate()?.apply {
            val px = (host.textSize * ICON_EM_RATIO).toInt().coerceAtLeast(1)
            setBounds(0, 0, px, px)
            setTint(ContextCompat.getColor(context, colorRes))
        }

    private fun dimen(resId: Int): Int =
        resources.getDimensionPixelSize(resId)

    companion object {
        /** 角标图标边长 / 字号 的比例（见 tintedIcon 注释） */
        private const val ICON_EM_RATIO = 0.85f

        /** 评分格式对齐后端口径：一位小数；整数分显示为 x.x */
        fun formatScore(score: Double): String =
            if (score > 0) String.format(java.util.Locale.US, "%.1f", score) else ""

        /** 创建一张带标准布局参数的卡片（供 RecyclerView / 容器复用） */
        fun create(parent: android.view.ViewGroup): JcFilmCard =
            JcFilmCard(parent.context).apply {
                // 不再自带 marginEnd/bottomMargin：间距统一由 CardGapDecoration 只加在
                // 「项与项之间」，避免最后一张把右/下边距顶成 2 倍（那就是对不齐的根因）。
                layoutParams = LayoutParams(
                    dimenOf(parent, R.dimen.jc_poster_card_width),
                    LayoutParams.WRAP_CONTENT,
                )
            }

        private fun dimenOf(parent: android.view.ViewGroup, resId: Int): Int =
            parent.resources.getDimensionPixelSize(resId)
    }
}