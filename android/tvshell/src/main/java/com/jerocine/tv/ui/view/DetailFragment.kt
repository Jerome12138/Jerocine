package com.jerocine.tv.ui.view

import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.R
import com.jerocine.shell.data.Card
import com.jerocine.shell.data.FilmDetail
import com.jerocine.shell.vm.DetailTvMeta
import com.jerocine.shell.data.HistoryItem
import com.jerocine.shell.data.resumeEpisodeIndex
import com.jerocine.shell.data.LocalFavoriteRecord
import com.jerocine.shell.data.LocalHistoryRecord
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.data.SkipDefaults
import com.jerocine.player.ui.JcUi
import com.jerocine.shell.data.detailResumeHistory
import com.jerocine.shell.playback.PlaybackCoordinator
import com.jerocine.tv.player.launchNativePlayer
import com.jerocine.shell.vm.DetailPlaybackSelection
import com.jerocine.shell.vm.DetailViewModel
import com.jerocine.shell.vm.LoadingPresenter
import com.jerocine.tv.NativeShellActivity
import com.jerocine.shell.vm.ActorNames
import com.jerocine.shell.vm.PosterMetrics
import com.jerocine.shell.vm.DetailRelatedPicker
import com.jerocine.shell.vm.UiState
import com.jerocine.shell.vm.detailEpisodeLabel
import com.jerocine.shell.vm.detailEpisodeSegments
import com.jerocine.shell.vm.deriveDetailTvModel
import com.jerocine.shell.vm.initialDetailPlaybackSelection
import com.jerocine.shell.vm.switchDetailSource
import kotlinx.coroutines.launch
import kotlin.math.ceil

class DetailFragment : Fragment(R.layout.fragment_detail) {
    private val viewModel: DetailViewModel by viewModels()
    private val mid: Long get() = requireArguments().getLong(ARG_MID)
    private val playbackCoordinator by lazy {
        PlaybackCoordinator { filmId, source, episode ->
            ServiceLocator.repository.playInfo(filmId, source, episode)
        }
    }

    private var detail: FilmDetail? = null

    /**
     * 「立即播放」准备中（2026-12-15 用户第 4 条）。
     *
     * 替代原来的 `isEnabled=false`：那会让按钮不可聚焦、焦点跳到「收藏」。
     * 只作重复点击的闸门，**不改任何视觉状态** —— 准备中的反馈由按钮右内侧的
     * 白色转圈表达（不换按钮底色，用户明确不要；靠 Z 抬升保证画在按钮之上）。
     */
    private var playInFlight = false
    private var resumeSource = ""
    private var resumeEpisode = 0
    private var resumeSec = 0.0
    /** 入口带来的预览信息（片名/封面）：首帧就能画出来，不必等接口 */
    private var hasPreview = false
    /** 自动起播只做一次（数据可能刷新两次） */
    private var autoPlayTriggered = false
    private var favorite = false
    private var selection = DetailPlaybackSelection("", 0, 0)
    private var selectionTouched = false
    private lateinit var sourceAdapter: DetailChoiceAdapter
    private lateinit var segmentAdapter: DetailChoiceAdapter
    /** 点击相关推荐：走既有导航（`NativeShellActivity.openDetail`），不在这里新写路由 */
    private fun openRelated(relatedMid: Long) {
        if (relatedMid <= 0 || relatedMid == mid) return
        (requireActivity() as NativeShellActivity).openDetail(relatedMid)
    }

    private lateinit var episodeAdapter: DetailChoiceAdapter

    /**
     * 相关推荐横向行：复用 [FilmCardAdapter] + [JcFilmCard]，图片走既有 TvImageLoader
     * （失败时占位由 loadTvBackdrop 的 placeholder/error 提供，行高由 dimen 固定 → 不塌陷）。
     * 该行**不请求初始焦点**（初始焦点仍在「播放」按钮，见 `play.requestFocus()`）；
     * 只有用户按 ↓ 才进入（布局 `detail_episode_list` 之后才轮到它，
     * `detail_related.nextFocusUp=detail_episode_list`）。
     *
     * 注意：2026-12-08 详情页版式重排后，「播放」按钮上移到简介之前，
     * 焦点链变成 演员条↓播放 →(下)播放源 → 选集 → ↑回选集、↓进相关推荐，
     * 原注释里的 `detail_play.nextFocusDown=detail_related` 已不再成立。
     */
    private val relatedAdapter = FilmCardAdapter(::openRelated)

    /** 演员姓名条：点一个名字就进演员页（入口必须可达） */
    private val actorChipAdapter = ActorChipAdapter { name ->
        (requireActivity() as NativeShellActivity).openActor(name)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val content = view.findViewById<View>(R.id.detail_content)
        val preview = view.findViewById<View>(R.id.detail_preview)
        val progress = view.findViewById<ProgressBar>(R.id.detail_progress)
        val skeleton = view.findViewById<SkeletonView>(R.id.detail_skeleton)
        val error = view.findViewById<TextView>(R.id.detail_error)
        val retry = view.findViewById<Button>(R.id.detail_retry)
        val back = view.findViewById<ImageButton>(R.id.detail_back)
        val play = view.findViewById<Button>(R.id.detail_play)
        val favoriteButton = view.findViewById<Button>(R.id.detail_favorite)
        val restart = view.findViewById<Button>(R.id.detail_restart)
        val relatedTitle = view.findViewById<View>(R.id.detail_related_title)
        val relatedList = view.findViewById<RecyclerView>(R.id.detail_related)
        val actorStrip = view.findViewById<RecyclerView>(R.id.detail_actor_strip)

        // 渐进式加载：先把入口带来的片名/封面画出来（不等接口）。
        // 没有预览参数（外部 deep link）时 hasPreview=false，退回原来的整屏骨架。
        val previewName = arguments?.getString(ARG_PREVIEW_NAME).orEmpty()
        val previewCover = arguments?.getString(ARG_PREVIEW_COVER).orEmpty()
        hasPreview = previewName.isNotBlank()
        if (hasPreview) {
            view.findViewById<TextView>(R.id.detail_preview_title).text = previewName
            val previewPoster = view.findViewById<ImageView>(R.id.detail_preview_poster)
            previewPoster.loadTvPoster(previewCover, previewName)
            // 圆角必须显式给 outline provider：background outline 在 API 23（投影仪）
            // 对带描边的 shape 取不稳，预览海报会变直角（用户报「图片没加圆角」）。
            // 与 JcFilmCard 的封面同一个做法。
            previewPoster.outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: android.view.View, outline: android.graphics.Outline) {
                    val r = resources.getDimension(R.dimen.jc_radius_lg)
                    outline.setRoundRect(0, 0, v.width, v.height, r)
                }
            }
            preview.isVisible = true
        }
        var contentRevealed = false

        setupPlaybackChoices(view)
        actorStrip.addItemDecoration(
            CardGapDecoration(resources.getDimensionPixelSize(R.dimen.jc_space_2)),
        )
        actorStrip.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(
            requireContext(), RecyclerView.HORIZONTAL, false,
        )
        actorStrip.adapter = actorChipAdapter
        actorStrip.itemAnimator = null
        // 相关推荐：6 列网格（最多 2 行），不再横向滚动 —— 遥控器上网格比横向滚动好遍历
        relatedList.layoutManager = BoundaryGridLayoutManager(requireContext(), RELATED_COLUMNS)
        relatedList.adapter = relatedAdapter
        relatedList.itemAnimator = null
        listOf<View>(back, retry, play, restart, favoriteButton).forEach { control ->
            control.installTvFocusAnimation()
        }
        back.setOnClickListener { requireActivity().onBackPressedDispatcher.onBackPressed() }
        retry.setOnClickListener { viewModel.load(mid) }
        viewModel.load(mid)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    when (state) {
                        UiState.Loading -> {
                            // 渐进式加载（2026-12-13 用户第 7 条）：
                            // 入口带过来的片名/封面已经画在预览层上，这时**不再盖整屏骨架**
                            // （那会把已带出来的信息又遮回去，用户看到的还是灰块）。
                            // 只有「没有预览」的入口（如外部 deep link）才退回骨架。
                            val loadingRender = LoadingPresenter.present(true)
                            skeleton.setMode(SkeletonView.Mode.DETAIL)
                            skeleton.isVisible = !hasPreview && loadingRender.skeletonVisible
                            progress.isVisible = loadingRender.progressVisible
                            content.isVisible = false
                            error.isVisible = false
                            retry.isVisible = false
                            preview.isVisible = hasPreview
                        }
                        is UiState.Error -> {
                            progress.isVisible = false
                            content.isVisible = false
                            error.text = state.message
                            error.isVisible = true
                            retry.isVisible = true
                        }
                        is UiState.Success -> {
                            // 骨架屏必须显式关掉：Loading 分支把它打开了，
                            // 只关 progress 会让灰卡一直盖在内容上（用户实测反馈）
                            skeleton.isVisible = LoadingPresenter.present(false).skeletonVisible
                            progress.isVisible = false
                            error.isVisible = false
                            retry.isVisible = false
                            preview.isVisible = false
                            content.isVisible = true
                            bindDetail(view, state.data.detail)
                            // 主信息先出（2026-12-15）：服务端这一步**跳过了推荐计算**
                            // （`films/{mid}?related=0`），所以标题/海报/源/集不用再等推荐。
                            // 推荐行先收起，等 viewModel.related 到了再填（见下方 collect）。
                            // 用 viewModel.related 的**当前值**而不是 state.data.related：
                            // 推荐是独立请求，可能比主信息先返回。StateFlow 只在值变化时发射，
                            // 若那一刻被下面 collect 跳过，之后永远不会再来一次 → 推荐行永不显示。
                            applyRelated(
                                view,
                                if (viewModel.related.value.isNotEmpty()) {
                                    viewModel.related.value
                                } else {
                                    state.data.related
                                },
                            )
                            if (!contentRevealed) {
                                contentRevealed = true
                                content.revealTvContent()
                            }
                        }
                    }
                }
            }
        }

        // 推荐独立成流：它比主信息慢，到了再填（主信息不等它）
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.related.collect { cards ->
                    if (cards.isEmpty()) return@collect
                    val v = view ?: return@collect
                    // 判据是「主信息已经绑过」（detail != null），不是 contentRevealed ——
                    // 后者要等 Success 分支跑完，会挡住比主信息先到的推荐
                    if (detail == null) return@collect
                    applyRelated(v, cards)
                }
            }
        }
    }

    /**
     * 填相关推荐。**空列表把标题与行一起隐藏**，不显示空占位。
     *
     * 只改 visibility 与高度、不 add/remove：这是 ScrollView 里的一个子块，增删会整页重排
     * （滚动位置与焦点都会跳）。行高按实际行数算 —— 固定 2 行在只有 1 行数据时留一大块空白，
     * 而 wrap_content 配 RecyclerView 在 ScrollView 里量不出高度。
     */
    private fun applyRelated(view: View, cards: List<Card>) {
        val related = DetailRelatedPicker.pick(cards, mid)
        val title = view.findViewById<View>(R.id.detail_related_title)
        val list = view.findViewById<RecyclerView>(R.id.detail_related)
        title.isVisible = related.isNotEmpty()
        list.isVisible = related.isNotEmpty()
        relatedAdapter.submitList(related)
        // 推荐是后补的：主信息已经渲染过、visibility 没变时不必重算高度（避免二次布局抖动）
        if (related.isEmpty()) return
        val rows = ((related.size + RELATED_COLUMNS - 1) / RELATED_COLUMNS)
            .coerceIn(1, RELATED_MAX_ROWS)
        list.layoutParams = list.layoutParams.apply { height = rows * relatedRowHeightPx(view) }
    }

    private fun bindDetail(view: View, value: FilmDetail) {
        detail = value
        if (!selectionTouched) {
            selection = initialDetailPlaybackSelection(playableSources(value), resumeSource, resumeEpisode)
        }
        val model = deriveDetailTvModel(value)
        view.findViewById<ImageView>(R.id.detail_backdrop).loadTvBackdrop(value.cover)
        val posterView = view.findViewById<ImageView>(R.id.detail_poster)
        // 圆角（2026-12-13）：显式 setRoundRect，不依赖 background outline ——
        // API 23（投影仪）上 background 的 outline 取不稳，详情页海报会变成直角。
        posterView.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: android.view.View, outline: android.graphics.Outline) {
                val r = v.resources.getDimension(R.dimen.jc_radius_lg)
                outline.setRoundRect(0, 0, v.width, v.height, r)
            }
        }
        posterView.clipToOutline = true
        posterView.loadTvPoster(value.cover, value.name)
        view.findViewById<TextView>(R.id.detail_title).text = value.name
        // 海报上的评分角标已删（2026-12-13 用户第 2 条：右边 chips 里已经有评分，
        // 海报上再放一个就是同一分数出现两次，且占了海报的画面）。
        val scoreText = DetailChips.scoreText(value.dbScore)
        // chips：评分 chip + 年份/分类/地区标签（首项走品牌渐变，对齐 web `.cur`）
        DetailChips.populateTags(view.findViewById(R.id.detail_chips), scoreText, model.chips)
        // 元信息：标签 muted + 值 secondary（web .jc-detail-tv__meta i{} 口径）
        view.findViewById<TextView>(R.id.detail_meta).text =
            DetailChips.buildMeta(requireContext(), model.meta)
        // 热度单独一行（2026-12-13 第 1 条）：原来拼在 meta 末尾，一行过长就整行省略，
        // 热度直接看不到。现在它有自己的 TextView，标签/值配色与 meta 一致。
        view.findViewById<TextView>(R.id.detail_hot).apply {
            if (model.hotBadge.isBlank()) {
                isVisible = false
            } else {
                isVisible = true
                text = DetailChips.buildMeta(
                    requireContext(),
                    listOf(com.jerocine.shell.vm.DetailTvMeta("热度", model.hotBadge)),
                )
            }
        }
        // 演职人员圆圈已在「选集」下方作为独立模块渲染（2026-12-13 第 1 条，
        // 与 web 非 TV 版同位置：选集 → 演职人员）。
        // 演员姓名条：拆分走 ActorNames，空则整条隐藏（不显示空「演员：」标签）
        // 演职人员 = 导演 + 主演（对齐 web 非 TV 版：两组并列显示，各自带角色标签）。
        // 导演在这里是**可点的圆圈**（进演员页），不再是右侧那行不可点的文字。
        val directors = ActorNames.split(value.director).map { ActorPerson(it, "导演") }
        val actors = ActorNames.split(value.actor).map { ActorPerson(it, "主演") }
        val people = directors + actors
        view.findViewById<View>(R.id.detail_actor_title).isVisible = people.isNotEmpty()
        view.findViewById<View>(R.id.detail_actor_strip).isVisible = people.isNotEmpty()
        actorChipAdapter.submitList(people)
        view.findViewById<TextView>(R.id.detail_summary).text = model.summary.ifBlank { "暂无简介" }
        renderPlaybackChoices(view)

        val play = view.findViewById<Button>(R.id.detail_play)
        val favoriteButton = view.findViewById<Button>(R.id.detail_favorite)
        val restart = view.findViewById<Button>(R.id.detail_restart)
        play.setOnClickListener { startPlayback(view) }
        // 「从头播放」（用户第 3 条）：清掉续播位置再从第 1 集 0 秒起播。
        // 主按钮是「继续播放」时它才有意义，所以有无进度时自动隐藏（见 bindResume）。
        restart.setOnClickListener {
            resumeSec = 0.0
            resumeEpisode = 0
            selection = selection.copy(episodeIndex = 0)
            renderPlaybackChoices(view)
            startPlayback(view)
        }
        favoriteButton.setOnClickListener { toggleFavorite(view, value) }
        // 初始就按「从头播放」的默认显隐（XML 里 gone）连一次邻居 ——
        // 续播数据回来之前用户也可能已经按了 →，不能等 bindResume 才修。
        rewirePlayRow(view)
        play.requestFocus()

        viewLifecycleOwner.lifecycleScope.launch {
            val remoteHistories = if (ServiceLocator.isLoggedIn) {
                ServiceLocator.userRepository.historyList(page = 1, size = 60)
            } else {
                emptyList()
            }
            applyResume(
                view,
                detailResumeHistory(
                    mid = value.mid,
                    isLoggedIn = ServiceLocator.isLoggedIn,
                    remoteHistories = remoteHistories,
                    localHistories = ServiceLocator.tokenStore.localHistories(),
                ),
                value,
                play,
            )
            favorite = if (ServiceLocator.isLoggedIn) {
                ServiceLocator.userRepository.isFavorite(value.mid)
            } else {
                ServiceLocator.tokenStore.isLocalFavorite(value.mid)
            }
            updateFavoriteButton(favoriteButton)
        }
    }

    private fun applyResume(view: View, history: HistoryItem?, detail: FilmDetail, play: Button) {
        if (selectionTouched) return
        resumeSource = history?.source()?.takeIf { source ->
            detail.sources.any { it.id == source }
        }.orEmpty()
        // P0-3c: 先按 epid 在续播源里重定位集下标（源内集序变化时老下标会失效），未命中回退老下标。
        // M1（2026-11-11 评审）：候选列表须与 `buildNativePlayerPayload` 的 `requestedEpisode` 同口径
        // （**过滤空 link 后**的下标）——否则源内有空 link 集时 epid 定位出的下标会错位到相邻集 ✗。
        val resumeEpisodes = detail.sources.firstOrNull { it.id == resumeSource }?.episodes.orEmpty()
            .filter { it.link.isNotBlank() }
        resumeEpisode = history?.let {
            resumeEpisodeIndex(it.epid, it.episodeNumber(), resumeEpisodes)
        } ?: 0
        resumeSec = history?.resumeSeconds() ?: 0.0
        selection = initialDetailPlaybackSelection(
            playableSources(detail),
            resumeSource,
            resumeEpisode,
        )
        renderPlaybackChoices(view)
        play.text = playbackButtonText()
        // 「从头播放」只在主按钮是「继续播放」时才需要：没有进度时主按钮本身就是从头
        view.findViewById<View>(R.id.detail_restart)?.isVisible = resumeSec > 0
        // 主按钮的右侧邻居随「从头播放」的显隐重连（2026-12-15 修）：
        // 布局里写死 `detail_play.nextFocusRight = detail_restart`，而该按钮在无进度时是 GONE
        // ⇒ 按 → 指向一个不可聚焦的视图，焦点原地不动，用户到不了「收藏」。
        rewirePlayRow(view)
        // 冷启动「继续观看」确认后直接起播（与 web「确认后直接进播放页」等价）。
        // 只做一次：数据可能刷新两次，重复起播会重启播放器。
        if (arguments?.getBoolean(ARG_AUTO_PLAY) == true && !autoPlayTriggered &&
            playableSources(detail).isNotEmpty()
        ) {
            autoPlayTriggered = true
            view.post { startPlayback(view) }
        }
    }

    /**
     * 「立即播放 / 从头播放 / 收藏」三个按钮的左右邻居重连。
     *
     * 静态 `nextFocus*` 只适合恒可见的控件：把「从头播放」隐藏后，主按钮的 `nextFocusRight`
     * 仍指向它（GONE 不可聚焦）→ 按 → 没有落点。这里按实际可见性重连：
     * 有「从头播放」时 play → restart → favorite；没有时 play ↔ favorite 直连。
     */
    private fun rewirePlayRow(view: View) {
        val play = view.findViewById<Button>(R.id.detail_play)
        val restart = view.findViewById<Button>(R.id.detail_restart)
        val favorite = view.findViewById<Button>(R.id.detail_favorite)
        if (restart.isVisible) {
            play.nextFocusRightId = R.id.detail_restart
            restart.nextFocusLeftId = R.id.detail_play
            restart.nextFocusRightId = R.id.detail_favorite
            favorite.nextFocusLeftId = R.id.detail_restart
        } else {
            play.nextFocusRightId = R.id.detail_favorite
            favorite.nextFocusLeftId = R.id.detail_play
        }
    }

    /**
     * 主按钮文案（2026-12-13 用户第 3 条，对齐 web TV 的
     * `继续观看 · {{ resumeRecord.episodeName }}`）。
     *
     * 有观看进度时带上**当前集名**——只写「继续播放」用户不知道会从哪一集接着放，
     * 尤其是多集剧里刚换过源/换过集的时候。
     */
    private fun playbackButtonText(): String {
        val value = detail ?: return "立即播放"
        if (resumeSec <= 0) return "立即播放"
        val source = playableSources(value).firstOrNull { it.id == selection.sourceId }
            ?: playableSources(value).firstOrNull()
        val label = source?.episodes?.getOrNull(selection.episodeIndex)?.episode?.trim().orEmpty()
        return if (label.isNotEmpty()) "继续观看 · $label" else "继续观看"
    }

    private fun startPlayback(view: View) {
        val value = detail ?: return
        val play = view.findViewById<Button>(R.id.detail_play)
        val error = view.findViewById<TextView>(R.id.detail_play_error)
        val source = selection.sourceId.ifBlank { value.sources.firstOrNull()?.id.orEmpty() }
        val episode = selection.episodeIndex
        val sourceInfo = value.sources.firstOrNull { it.id == source } ?: value.sources.firstOrNull()
        val isSeries = sourceInfo != null && sourceInfo.episodes.size > 1

        // **不 disable 按钮**（2026-12-15 用户第 4 条）：视图一 disable 就不可聚焦，
        // 焦点会被系统甩到下一个可聚焦控件（右侧「收藏」），用户看到的就是
        // 「点立即播放，焦点跑到收藏上」。这里改成"保持可聚焦、用标记挡住重复点击"。
        if (playInFlight) return
        playInFlight = true
        val startedAt = android.os.SystemClock.elapsedRealtime()
        // 加载态: 按钮左侧播放图标换成旋转 loading（2026-12-25 用户口径, 原右侧转圈已删）
        setPlaySpinner(play, true)
        error.isVisible = false
        viewLifecycleOwner.lifecycleScope.launch {
            val skip = if (ServiceLocator.isLoggedIn) {
                ServiceLocator.userRepository.skipFor(value.mid)
            } else {
                ServiceLocator.tokenStore.localSkipFor(value.mid)
            }
            runCatching {
                playbackCoordinator.prepare(
                    mid = value.mid,
                    source = source,
                    episode = episode,
                    resumeSec = resumeSec,
                    skipIntroSec = skip?.intro ?: if (isSeries) SkipDefaults.INTRO else 0,
                    skipOutroSec = skip?.outro ?: if (isSeries) SkipDefaults.OUTRO else 0,
                )
            }.onSuccess { payload ->
                // 2026-12-25: 无论是否登录都写本地历史 —— 冷启动「继续观看」弹窗读本地记录
                // (登录态此前不写 ⇒ 本地记录缺失/陈旧, 弹窗集号错)
                run {
                    // U6（2026-11-11 拍板按 c）：匿名态写本地历史也**只写服务端下发的 epid**（端侧不再自算，
                    // 避免与落库口径并存两种变体）。下标口径与 `buildNativePlayerPayload` 对齐
                    // （**过滤空 link 后**的位置）；服务端未派生 ⇒ 空串（不产错值，端侧自然回退下标）。
                    val chosen = value.sources.firstOrNull { it.id == payload.currentSourceId }
                        ?: value.sources.firstOrNull()
                    val epid = chosen?.episodes.orEmpty()
                        .filter { it.link.isNotBlank() }
                        .getOrNull(payload.startIndex)?.epid.orEmpty()
                    ServiceLocator.tokenStore.upsertLocalHistory(
                        LocalHistoryRecord(
                            mid = value.mid,
                            source = payload.currentSourceId,
                            episodeIndex = payload.startIndex,
                            progress = resumeSec,
                            name = value.name,
                            cover = value.cover,
                            cName = value.cName,
                            remarks = value.remarks,
                            epid = epid,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
                // 「准备中」至少显示这么长时间再跳播放器（2026-12-15 用户第 4 条：
                // 原来命中缓存时 payload 几毫秒就回来了，转圈还没绘制就已 startActivity，
                // 用户看到的是"点了没反应"。留一小段可见反馈时间，主观上更快，也更明确。）
                val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                if (elapsed < PREPARE_FEEDBACK_MS) {
                    kotlinx.coroutines.delay(PREPARE_FEEDBACK_MS - elapsed)
                }
                launchNativePlayer(requireContext(), payload)
            }.onFailure { throwable ->
                error.text = throwable.message ?: "播放失败"
                error.isVisible = true
            }
            setPlaySpinner(play, false)
            playInFlight = false
        }
    }

    /**
     * 播放按钮左侧图标切换（2026-12-25）：加载时换成旋转 loading（[R.drawable.jc_ic_loading]），
     * 结束换回播放图标。转圈动画由 animated-rotate 的 scheduleSelf 驱动（Drawable.Container 回调
     * 到按钮 invalidate），使用完必须 [android.graphics.drawable.Animatable.stop]。
     */
    private fun setPlaySpinner(play: Button, loading: Boolean) {
        val current = play.compoundDrawablesRelative.firstOrNull()
        if (current is android.graphics.drawable.Animatable) current.stop()
        if (loading) {
            // ⚠️ 必须先挂上 drawable 再 start（2026-12-25 真机实锤不转）:
            // compound drawable 的 invalidateSelf 回调（Callback）在 setCompoundDrawables
            // 那一刻才由 View 挂上 —— 先 start 的话旋转帧 invalidate 无人接收, 永不重绘 = 永不转
            play.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.jc_ic_loading, 0, 0, 0)
            (play.compoundDrawablesRelative.firstOrNull() as? android.graphics.drawable.Animatable)?.start()
        } else {
            play.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.jc_ic_play, 0, 0, 0)
        }
    }

    private fun toggleFavorite(view: View, value: FilmDetail) {
        val button = view.findViewById<Button>(R.id.detail_favorite)
        button.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            favorite = if (ServiceLocator.isLoggedIn) {
                ServiceLocator.userRepository.toggleFavorite(value.mid)
            } else {
                ServiceLocator.tokenStore.toggleLocalFavorite(
                    LocalFavoriteRecord(
                        mid = value.mid,
                        name = value.name,
                        cover = value.cover,
                        cName = value.cName,
                        remarks = value.remarks,
                        createdAt = System.currentTimeMillis(),
                    ),
                )
            }
            updateFavoriteButton(button)
            button.isEnabled = true
        }
    }

    private fun updateFavoriteButton(button: Button) {
        button.text = if (favorite) "已收藏" else "收藏"
        button.isSelected = favorite
        // web `.jc-tv-btn.cyan` 连文字都是青的；按钮底色由 jc_tv_btn 的 selected 态给
        button.setTextColor(
            ContextCompat.getColor(
                requireContext(),
                // jc_accent / jc_text 定义在 :player-core（外壳不重复定义）
                if (favorite) com.jerocine.player.R.color.jc_accent
                else com.jerocine.player.R.color.jc_text,
            ),
        )
    }

    private fun setupPlaybackChoices(view: View) {
        sourceAdapter = DetailChoiceAdapter(R.layout.item_detail_source) { sourceId ->
            val value = detail ?: return@DetailChoiceAdapter
            selectionTouched = true
            selection = switchDetailSource(
                playableSources(value),
                sourceId,
                selection.episodeIndex,
            )
            resumeSource = selection.sourceId
            resumeEpisode = selection.episodeIndex
            renderPlaybackChoices(view)
        }
        segmentAdapter = DetailChoiceAdapter(R.layout.item_detail_choice) { segment ->
            selectionTouched = true
            selection = selection.copy(segmentIndex = segment.toIntOrNull() ?: 0)
            renderPlaybackChoices(view)
        }
        episodeAdapter = DetailChoiceAdapter(R.layout.item_detail_episode) { episode ->
            selectionTouched = true
            resumeSec = 0.0
            selection = selection.copy(episodeIndex = episode.toIntOrNull() ?: 0)
            resumeSource = selection.sourceId
            resumeEpisode = selection.episodeIndex
            // 用户手动选集后就是「从头播这一集」，不再显示「继续观看」+旧进度
            view.findViewById<Button>(R.id.detail_play).text = "立即播放"
            renderPlaybackChoices(view)
            // 2026-12-13 修复：点选集直接起播。
            // 电视上「选中某一集」的唯一意图就是看这一集，之前只更新选择态、还得再按一次
            // 「立即播放」——用户报「选集点击之后不能直接播放」即此。
            startPlayback(view)
        }

        // 源 / 分段 / 选集三个 chip 列表：间距统一由 CardGapDecoration 加在项与项之间，
        // chip 自身不再带 margin —— 否则末列/末项会把右、下顶成两倍，四周就不对称了
        // （与影片卡用的是同一套规则，用户反复提过「左右上下间距要一致」）。
        val chipGap = resources.getDimensionPixelSize(R.dimen.jc_poster_grid_gap)
        view.findViewById<RecyclerView>(R.id.detail_source_list).apply {
            layoutManager = BoundaryHorizontalLayoutManager(context)
            adapter = sourceAdapter
            itemAnimator = null
            addItemDecoration(CardGapDecoration(chipGap))
        }
        view.findViewById<RecyclerView>(R.id.detail_segment_list).apply {
            layoutManager = BoundaryHorizontalLayoutManager(context)
            adapter = segmentAdapter
            itemAnimator = null
            addItemDecoration(CardGapDecoration(chipGap))
        }
        view.findViewById<RecyclerView>(R.id.detail_episode_list).apply {
            layoutManager = BoundaryGridLayoutManager(context, EPISODE_COLUMNS)
            adapter = episodeAdapter
            itemAnimator = null
            addItemDecoration(CardGapDecoration(chipGap))
        }
    }

    private fun renderPlaybackChoices(view: View) {
        val value = detail ?: return
        val sources = playableSources(value)
        val panel = view.findViewById<View>(R.id.detail_playback_choices)
        val play = view.findViewById<Button>(R.id.detail_play)
        panel.isVisible = sources.isNotEmpty()
        play.isEnabled = sources.isNotEmpty()
        if (sources.isEmpty()) return

        if (sources.none { it.id == selection.sourceId }) {
            selection = initialDetailPlaybackSelection(sources, resumeSource, resumeEpisode)
        }
        val source = sources.first { it.id == selection.sourceId }
        val safeEpisode = selection.episodeIndex.coerceIn(0, source.episodes.lastIndex)
        val segments = detailEpisodeSegments(source.episodes.size)
        val safeSegment = if (segments.isEmpty()) 0 else {
            selection.segmentIndex.coerceIn(0, segments.lastIndex)
        }
        selection = selection.copy(episodeIndex = safeEpisode, segmentIndex = safeSegment)

        sourceAdapter.submitList(sources.map { item ->
            DetailChoiceItem(
                key = item.id,
                label = item.name.ifBlank { item.id },
                selected = item.id == selection.sourceId,
                // 集数搬到右上角标（截图里 lz 上方那个「42」），不再挤在名字后面
                badge = item.episodes.size.toString(),
            )
        })

        val segmentList = view.findViewById<RecyclerView>(R.id.detail_segment_list)
        segmentList.isVisible = segments.isNotEmpty()
        segmentAdapter.submitList(segments.mapIndexed { index, item ->
            DetailChoiceItem(index.toString(), item.label, index == selection.segmentIndex)
        })

        val visibleRange = segments.getOrNull(selection.segmentIndex)?.let { it.start..it.end }
            ?: source.episodes.indices
        episodeAdapter.submitList(visibleRange.map { index ->
            DetailChoiceItem(
                key = index.toString(),
                label = detailEpisodeLabel(value.name, source.episodes[index].episode, index),
                selected = index == selection.episodeIndex,
            )
        })
        // web TvSectionHeader：标题「选集」+ 副标题「共 N 集 · M 条线路」
        view.findViewById<TextView>(R.id.detail_episode_title).text = "选集"
        view.findViewById<TextView>(R.id.detail_episode_sub).text =
            "共 ${source.episodes.size} 集 · ${sources.size} 条线路"

        val rows = ceil(visibleRange.count() / EPISODE_COLUMNS.toDouble()).toInt().coerceAtLeast(1)
        view.findViewById<RecyclerView>(R.id.detail_episode_list).layoutParams =
            view.findViewById<RecyclerView>(R.id.detail_episode_list).layoutParams.apply {
                height = JcUi.dp(requireContext(), rows * EPISODE_ROW_HEIGHT_DP)
            }
    }


    private fun playableSources(value: FilmDetail) = value.sources.filter { it.episodes.isNotEmpty() }

    /**
     * 相关推荐的单行高度（px）。
     *
     * 不再写死常量：卡片整高依赖**当前列表实测宽**（列宽 → 封面 3:4 高 → 卡片整高），
     * 写死一个 dp 值在别的视口上就会多留或少留一块空白。
     * 与 PosterMetrics 同一套算式，和首页面板/网格页完全同源。
     */
    private fun relatedRowHeightPx(root: View): Int {
        val listW = root.findViewById<View>(R.id.detail_related).width
        val gapPx = resources.getDimensionPixelSize(R.dimen.jc_poster_grid_gap)
        val usable = if (listW > 0) listW else resources.displayMetrics.widthPixels
        val col = PosterMetrics.columnWidthPx(usable, RELATED_COLUMNS, gapPx)
        // 行高 = 卡片整高（含自身底边距）+ 一行内的项间距
        return PosterMetrics.cardHeightPx(col) + gapPx
    }

    companion object {
        /** 「准备中」转圈至少可见的时长（ms）——见 startPlayback 里的说明 */
        private const val PREPARE_FEEDBACK_MS = 350L

        private const val ARG_MID = "mid"
        private const val ARG_PREVIEW_NAME = "previewName"
        private const val ARG_PREVIEW_COVER = "previewCover"
        private const val ARG_AUTO_PLAY = "autoPlay"
        // 6 列 —— 对齐 web `.jc-detail-tv__section .jc-tv-eps`（截图也是 6 列）。
        // 集格在 960 视口下宽度 ≈ (864 - 5*8)/6 ≈ 137dp，集名「20261022上」放得下。
        private const val EPISODE_COLUMNS = 6
        // 行高跟 item_detail_episode 走：36dp 标签 + 8dp 底距 = 44
        // 集格 36dp + 上下 gap 8dp（web gap jc-space-2）→ 行高 44
        private const val EPISODE_ROW_HEIGHT_DP = 44

        /** 相关推荐列数（对齐 web `.jc-detail-tv__relate-grid` 的 6 列） */
        private const val RELATED_COLUMNS = 6

        /** 相关推荐最多几行（用户第 7 条：2 行即可，不要滚动） */
        private const val RELATED_MAX_ROWS = 2



        /**
         * @param previewName  入口卡片上的片名（渐进式加载：首帧就能显示）
         * @param previewCover 入口卡片上的封面
         */
        /**
         * @param autoPlay 数据绑定完直接起播（冷启动「继续观看」确认后走这条，
         *   与 web「确认后直接进播放页」等价；用户不必再按一次「继续观看」）。
         */
        fun newInstance(
            mid: Long,
            previewName: String = "",
            previewCover: String = "",
            autoPlay: Boolean = false,
        ) = DetailFragment().apply {
            arguments = bundleOf(
                ARG_MID to mid,
                ARG_PREVIEW_NAME to previewName,
                ARG_PREVIEW_COVER to previewCover,
                ARG_AUTO_PLAY to autoPlay,
            )
        }
    }
}
