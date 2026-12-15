package com.jerocine.tv

import android.os.Bundle
import android.os.SystemClock
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.jerocine.player.ui.BrandSplashView
import com.jerocine.player.ui.GlassToast
import com.jerocine.player.ui.JcDeviceDiagnostics
import com.jerocine.player.ui.JcDialog
import com.jerocine.player.ui.JcServerUrlPrompt
import com.jerocine.player.data.DoubleBackExitGate
import com.jerocine.shell.data.HistoryReq
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.settings.ShellPrefs
import com.jerocine.shell.data.isPlayerHistoryEvent
import com.jerocine.player.JerocinePlayer
import com.jerocine.shell.vm.reduceMotionLabel
import com.jerocine.shell.vm.reduceMotionLabelWithTier
import com.jerocine.tv.ui.view.AccountGuideFragment
import com.jerocine.tv.ui.view.ActorFragment
import com.jerocine.tv.ui.view.HotBoardFragment
import com.jerocine.tv.ui.view.DetailFragment
import com.jerocine.tv.ui.view.HomeFragment
import com.jerocine.tv.ui.view.SearchFragment
import com.jerocine.tv.ui.view.CategoryFragment
import com.jerocine.tv.ui.view.CategoryLibraryFragment
import com.jerocine.tv.ui.view.LoginDialogFragment
import com.jerocine.tv.ui.view.HistoryFragment
import com.jerocine.tv.ui.view.FavoritesFragment
import com.jerocine.shell.data.LiveLastViewed
import com.jerocine.shell.platform.LiveLastViewedStore
import com.jerocine.tv.player.launchLiveCatalog
import com.jerocine.tv.player.launchNativePlayer
import com.jerocine.player.ui.JcSettingsDrawer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class NativeShellActivity : FragmentActivity(), JcSettingsDrawer.JcSettingsHost {
    private val exitGate = DoubleBackExitGate()
    private var settingsDrawer: JcSettingsDrawer? = null

    /**
     * 冷启动品牌启动画面（2026-12-15 用户第 1 条）。
     *
     * 为什么要：首次安装/无落盘快照时，首页要等网络才有数据，那段时间只有骨架灰块 ——
     * 用户明确说"不好看"。这里改成 web 时代那套品牌首屏（logo + 站名 + 呼吸点），
     * 数据到位（`HomeFragment` 首屏绘制完）再淡出。
     *
     * 三条约束沿用 player-core 的实现：不吃遥控器按键（不可聚焦）、不改变系统 splash 底色、
     * **必须有超时兜底**（任何原因没收到"内容就绪"也不至于卡在首屏）。
     */
    private var brandSplash: BrandSplashView? = null

    /** 「继续观看」每次冷启动只提示一次（web 的 sessionStorage 去重等价物） */
    private val resumePromptOnce = com.jerocine.shell.vm.ResumePrompt.Once()
    /** 直播起播在途标志：防连点重复拉数据/重复起播放器 */
    private var liveLaunching = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 全屏沉浸（2026-12-12）：这是横屏电视/大屏界面，不是手机表单。
        // 原来把 systemBars 的高度全当成页面 padding —— 实测状态栏 152px(46.8dp)、
        // 导航栏 65px(20dp)，顶上白白让出 47dp、底下让出 20dp，用户看到的就是
        // 「顶部内间距太高」+「底部安卓控制条区域太高」。
        // 改为：隐藏系统栏（从底部上滑仍可临时唤出，手势返回不受影响），
        // 页面 padding 只保留**屏幕挖孔**的横向避让。
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        // 底部系统导航栏(手势条/三键条)与页面背景同色
        window.navigationBarColor =
            androidx.core.content.ContextCompat.getColor(this, com.jerocine.player.R.color.jc_bg)
        // 内容允许延伸进挖孔区：本机横屏挖孔在左侧 46.8dp，而页面级横向边距
        // jc_tv_safe 已经是 48dp —— 页面自己的留白比挖孔还宽，内容天然就避开了。
        // 之前额外给 root 垫 cutout.left 是错的：左侧变成 46.8+48=94.8dp、右侧只有 48dp，
        // 屏幕左边一大条空白，就是用户看到的「左右没占满」。
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        setContentView(R.layout.activity_native_shell)
        // 安全区：systemBars 隐减后是 0；用户从底边上滑临时唤出系统栅时再补上 padding，
        // 保证临时条不会盖住内容。不再取 displayCutout（理由见上）。
        val root = findViewById<android.view.View>(R.id.page_container)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        JerocinePlayer.config().setCallback(::handlePlayerEvent)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // 抽屉打开时, BACK 仅关抽屉
                if (settingsDrawer?.isShowing == true) {
                    settingsDrawer?.hide()
                    return
                }
                if (supportFragmentManager.backStackEntryCount > 0) {
                    supportFragmentManager.popBackStack()
                    return
                }
                // 首页 / 分类页 / 热榜页的返回阶梯（用户 2026-12-15 定的期望行为）：
                //   ① 焦点不在顶栏导航 → 先回导航栏，这一下返回到此为止；
                //   ② 焦点在导航栏 + 内容区停在分类/热榜 Tab → 回「首页」看板；
                //   ③ 焦点在导航栏 + 已在首页看板 → 退出闸门（提示 → 再按一次退出）。
                // Tab 不占返回栈，所以整段放在「判空返回栈」之后：二级页仍由 popBackStack 消费。
                homeFragment?.let { home ->
                    if (home.scrollTopAndFocusNav()) return
                    if (home.isOnTab()) {
                        home.backToHomeTab()
                        return
                    }
                }
                if (exitGate.shouldExit(SystemClock.elapsedRealtime())) {
                    finish()
                } else {
                    GlassToast.show(this@NativeShellActivity, "再按一次退出应用")
                }
            }
        })
        supportFragmentManager.addOnBackStackChangedListener {
            if (supportFragmentManager.backStackEntryCount > 0) exitGate.reset()
        }

        if (savedInstanceState == null) {
            // **新开一次应用**：清掉首页锚点，让首页从开头开始。
            // 这是个进程级 object（见 HomeFocusRestorer 注释）：用户从桌面重开时进程往往还在，
            // 不清就会「恢复上次关闭前的焦点」，而用户要的是重新打开从头开始。
            // 从二级页返回 / 从后台切回来不会走到这里，那条路径的「回到离开位置」不受影响。
            com.jerocine.shell.focus.HomeFocusRestorer.reset()
            supportFragmentManager.beginTransaction()
                .replace(R.id.page_container, HomeFragment.newInstance())
                .commit()
        }
        if (savedInstanceState == null) showBrandSplash()
        maybeResumeLive(savedInstanceState)
        // 冷启动「继续观看」提示（web 壳 App.vue 的 maybePromptResume，迁原生壳时漏搬了）
        maybePromptResume(savedInstanceState)
    }

    /**
     * 冷启动「继续观看」提示（2026-12-14 补）。
     *
     * 等价物是 web 壳的 `maybePromptResume`：仅冷启动一次、取最近一条观看历史、
     * 弹「继续观看 / 取消」，确认后**直接续播**（不是跳详情页再点一次）。
     *
     * 数据来源优先本地历史（播放时就会写本地，冷启动立刻有），
     * 本地为空且已登录时再等一次远程同步（web 那边也是最多等 ~4s）。
     * 判定与文案在 `ResumePrompt`（纯逻辑、5 条用例）。
     */
    private fun maybePromptResume(savedInstanceState: android.os.Bundle?) {
        if (savedInstanceState != null) return
        // 直播续播已经把人带走了，就不要再压一个点播弹窗
        if (isFinishing() || isDestroyed()) return
        val once = resumePromptOnce
        if (once.alreadyPrompted()) return
        // 首页要先挂上：弹窗压在空窗口上会闪一下
        window.decorView.postDelayed({
            if (isFinishing() || isDestroyed()) return@postDelayed
            waitForResumeRecord(deadlineMs = 4000) { rec ->
                if (rec == null) return@waitForResumeRecord
                val content = com.jerocine.shell.vm.ResumePrompt.plan(
                    name = rec.name,
                    mid = rec.mid,
                    episodeLabel = "",
                    episodeIndex = rec.episodeIndex,
                    once = once,
                ) ?: return@waitForResumeRecord
                once.markPrompted()
                com.jerocine.player.ui.JcDialog.message(this)
                    .title(content.title)
                    .message(content.desc)
                    .confirmButton("继续观看") { openDetail(content.mid, autoPlay = true) }
                    .cancelButton("取消")
                    .show()
            }
        }, RESUME_PROMPT_DELAY_MS)
    }

    /**
     * 等一条可用的观看记录：先看本地，立刻就有；没有且已登录再每 250ms 轮询远程，
     * 最多等到 deadlineMs（与 web「最多等 ~4s」同口径）。
     */
    private fun waitForResumeRecord(
        deadlineMs: Long,
        attempt: Int = 0,
        onReady: (com.jerocine.shell.data.LocalHistoryRecord?) -> Unit,
    ) {
        val local = runCatching { ServiceLocator.tokenStore.localHistories() }.getOrDefault(emptyList())
        val hit = local.firstOrNull { it.mid > 0 && it.name.isNotBlank() }
        if (hit != null) {
            onReady(hit)
            return
        }
        if (!ServiceLocator.isLoggedIn || attempt * RESUME_PROMPT_POLL_MS >= deadlineMs) {
            onReady(null)
            return
        }
        // 已登录但没有本地记录：请求一次远程历史，回来后写本地缓存再读
        lifecycleScope.launch {
            runCatching { ServiceLocator.userRepository.historyList(page = 1, size = 5) }
            val again = runCatching { ServiceLocator.tokenStore.localHistories() }.getOrDefault(emptyList())
            val r = again.firstOrNull { it.mid > 0 && it.name.isNotBlank() }
            if (r != null) {
                onReady(r)
            } else {
                window.decorView.postDelayed({
                    waitForResumeRecord(deadlineMs, attempt + 1, onReady)
                }, RESUME_PROMPT_POLL_MS)
            }
        }
    }

    /**
     * 冷启动续播直播（用户 2026-12-04 要求）：上一次播放**是直播且看满 30 分钟**，
     * 退出应用后再次启动直接进直播页，源/频道沿用 LiveLastViewed 的记忆。
     *
     * <p>标记由 LivePlayerActivity 退出时置位、点播播放器启动时清除；
     * 这里 consume 一次即失效 —— 只续播一次，不会每次开 App 都被拽进直播。
     * {@code savedInstanceState != null} 时不续播：那是配置变更/进程重建，
     * 系统本来就会恢复用户原来的页面。
     */
    private fun maybeResumeLive(savedInstanceState: android.os.Bundle?) {
        if (savedInstanceState != null) return
        val now = System.currentTimeMillis()
        if (!com.jerocine.player.data.LiveResume.consume(this, now)) return
        // 等首帧挂载完再起播：立刻拉数据会跟首页加载抢主线程，也看不到任何进入反馈
        window.decorView.post { openLive() }
    }

    /**
     * 回首页（2026-12-13）：分类页 / 热榜页的顶部导航栏里点「首页」走这里。
     *
     * 用 replace 而不是 popBackStack —— 顶层导航栏是「平级切换」语义，
     * 不是「返回上一级」；返回仍由系统返回键负责。
     * 首页的滚动位置与焦点由 HomeFocusRestorer（跨实例）恢复，不会被这次 replace 丢掉。
     */
    fun openHome() {
        // 已在首页：只把内容区切回看板
        homeFragment?.let { it.backToHomeTab(); return }
        // 否则把栈弹空 —— 首页是第一页、其视图被 hide 保留着，pop 回来即原状态
        // （2026-12-14：原来用 replace 新建首页，等于把滚动/焦点全丢了）
        if (!supportFragmentManager.popBackStackImmediate(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)) {
            // 栈空但仍不是首页（例如从冷启动续播直播直接进播放器后返回）：重建首页
            supportFragmentManager.beginTransaction()
                .replace(R.id.page_container, HomeFragment.newInstance())
                .commit()
        }
    }

    /**
     * 推入一个二级页面（2026-12-14，B 方案：`add + hide` 而不是 `replace`）。
     *
     * 为什么改：`replace` 会**销毁**上一页的视图，回来时是一个全新实例 ——
     * 滚动位置、焦点、已加载的数据全都要靠手工恢复（我前几轮一直在补这些补丁，
     * 首页锚点、InitialContentFocus、跨实例 FocusRestorer 都是为它打的）。
     * 改成 `add + hide` 后上一页的视图**原地保留**，pop 回来时 hide/show 反转，
     * 焦点与滚动天然回到离开时的样子 —— 这就是用户要的「返回时回到之前点击的焦点」。
     *
     * 代价是内存：栈里各页视图常驻。本机投影仪堆上限仅 30MB，
     * 所以把隐藏页的 maxLifecycle 压到 STARTED（停掉动画/协程刷新），避免继续占 CPU。
     */
    private fun pushPage(fragment: Fragment) {
        val fm = supportFragmentManager
        val tx = fm.beginTransaction().setReorderingAllowed(true)
        // 取**当前可见**的那个（add/hide 之后容器里会有多个 fragment，
        // findFragmentById 可能返回已经被 hide 的旧页，那样新页会叠在可见页上面）
        val current = fm.fragments.firstOrNull { !it.isHidden }
        if (current != null) {
            tx.hide(current)
            tx.setMaxLifecycle(current, androidx.lifecycle.Lifecycle.State.STARTED)
            tx.add(R.id.page_container, fragment, fragment.javaClass.simpleName + "#" + (++pageSeq))
        } else {
            tx.replace(R.id.page_container, fragment)
        }
        tx.addToBackStack(fragment.javaClass.simpleName)
        tx.commit()
    }

    private var pageSeq = 0

    /**
     * **当前可见的**首页（add/hide 方案下容器里可能同时躺着多个 fragment，
     * `findFragmentById` 只保证「找到第一个」，可能是被 hide 的首页 ——
     * 用它会误判「首页在显示」，于是点分类时不切页面也不切 Tab，什么都不发生）。
     */
    private val homeFragment: HomeFragment?
        get() = supportFragmentManager.fragments.firstOrNull { it is HomeFragment && !it.isHidden } as? HomeFragment

    fun openDetail(mid: Long, autoPlay: Boolean = false) {
        // 渐进式加载：把入口卡片的片名/封面一并带过去，详情页首帧就能画出来，
        // 不必等 /film/detail（见 CardPreviewCache 与 DetailFragment 的 hasPreview）。
        val preview = com.jerocine.shell.vm.CardPreviewCache.get(mid)
        pushPage(
            DetailFragment.newInstance(
                mid,
                previewName = preview?.name.orEmpty(),
                previewCover = preview?.cover.orEmpty(),
                autoPlay = autoPlay,
            ),
        )
    }

    fun openAccountGuide(kind: com.jerocine.shell.vm.AccountGuideKind) {
        pushPage(AccountGuideFragment.newInstance(kind))
    }

    /**
     * 热榜（2026-12-14 导航 A 方案）：首页在时**切内容区 Tab**，不换页面 ——
     * 这样导航条与焦点都不重建，也能连续切 Tab。
     * 不在首页（比如从片库点进来）才退回「推入一页」的旧路径。
     */
    fun openHotBoard() {
        val home = homeFragment
        if (home != null) {
            home.switchToHotBoard()
            return
        }
        // 热榜页只有「嵌入首页内容区」这一种形态（见 HotBoardFragment 注释），
        // 不能独立推入 —— 否则会出现一个没有导航栏、也没有返回按钮的死页面。
        // 所以先弹回首页（视图保留着），再切 Tab。
        supportFragmentManager.popBackStackImmediate(
            null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE,
        )
        window.decorView.post { homeFragment?.switchToHotBoard() }
    }

    fun openActor(name: String) {
        pushPage(ActorFragment.newInstance(name))
    }

    fun openSearch() {
        pushPage(SearchFragment.newInstance())
    }

    /** 分类（同上）：首页在时切 Tab；否则先弹回首页再切（分类页只有嵌入形态） */
    fun openCategory(pid: Long) {
        val home = homeFragment
        if (home != null) {
            home.switchToCategory(pid)
            return
        }
        supportFragmentManager.popBackStackImmediate(
            null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE,
        )
        window.decorView.post { homeFragment?.switchToCategory(pid) }
    }

    fun openCategoryLibrary(pid: Long, categoryName: String, sort: String = "") {
        pushPage(CategoryLibraryFragment.newInstance(pid, categoryName, sort))
    }

    /**
     * 打开扫码登录**弹窗**（2026-12-14 用户要求：不要独立页面）。
     *
     * 用 DialogFragment 而不是 pushPage：登录是「临时操作」，不该进返回栈 ——
     * 否则按返回会退一层页面栈、背景页面也被替换掉。现在背景留在下面，关窗即回到原焦点。
     * 已在显示时不重复弹（金刚区多点两下不会叠出两层）。
     */
    fun openLogin() {
        if (supportFragmentManager.findFragmentByTag(LoginDialogFragment.TAG) != null) return
        LoginDialogFragment().show(supportFragmentManager, LoginDialogFragment.TAG)
    }

    fun openHistory() {
        pushPage(HistoryFragment.newInstance())
    }

    fun openFavorites() {
        pushPage(FavoritesFragment.newInstance())
    }

    /**
     * 直播：不进频道列表页，**直接起播放器**（目录由播放器自取，见 catalog 模式）。
     * 换源 = 播放器「源」面板，切频道 = 播放器「频道列」（与影片换源/切集同一套 UI）。
     * 起点优先恢复上次观看的源/频道，否则第一个有频道的源。
     */
    fun openLive() {
        if (liveLaunching) return
        liveLaunching = true
        try {
            // 2026-12-04: 起播放器就走，不再在这里预拉「全部源 × 全部频道」
            // （冷启动实测要 3.5s，点卡片后像没反应）。取数逻辑已下沉到 player-core 的
            // catalog 模式：先显示加载态 → 拉上次看的源起播 → 其余源后台补。
            launchLiveCatalog(this, ServiceLocator.effectiveApiBase)
        } finally {
            liveLaunching = false
        }
    }

    fun openSettings() {
        if (settingsDrawer == null) {
            settingsDrawer = JcSettingsDrawer(
                this,
                getSharedPreferences(ShellPrefs.NAME, MODE_PRIVATE),
                this
            )
        }
        settingsDrawer?.show()
    }

    /**
     * MENU 键 → 切换设置抽屉(与 web 壳同语义)
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {

        if (event.keyCode == android.view.KeyEvent.KEYCODE_MENU
            && event.action == android.view.KeyEvent.ACTION_DOWN
        ) {
            if (settingsDrawer?.isShowing == true) settingsDrawer?.hide()
            else openSettings()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // ==================== JcSettingsDrawer.JcSettingsHost 实现 ====================

    /**
     * 设置抽屉的「刷新」（2026-12-14 修「点了没反应」）。
     *
     * 原因：原来只做 detach/attach 重建视图，但 ViewModel 活着、响应缓存也在 TTL 内，
     * 数据原样返回 → 用户看不到任何变化。现在先清掉内存响应缓存，再让页面**主动重载**；
     * 页面没实现 [TvRefreshable] 时退回重建视图（至少重跑一次 onViewCreated 的加载）。
     */
    override fun onRefreshPage() {
        // **三个仓库都要清**（2026-12-14 审查修正）：原先只清 FilmRepository，
        // 于是历史/收藏（走 UserRepository）与直播（走 LiveRepository）刷新时
        // 缓存仍在 TTL 内，数据原样返回 —— 用户看到的就是「点了刷新没反应」。
        runCatching { ServiceLocator.repository.clearCaches() }
        runCatching { ServiceLocator.userRepository.clearUserCache() }
        runCatching { ServiceLocator.liveRepository.clearCaches() }

        // 取**当前可见**的 fragment：add/hide 方案下容器里会有多个（隐藏的仍留在 FM 里），
        // lastOrNull() 可能拿到已经 hide 的旧页 —— 那样刷新的是一张看不见的页面。
        val top = supportFragmentManager.fragments.firstOrNull { !it.isHidden }
        if (top is TvRefreshable) {
            top.refreshData()
            toast("已刷新")
            return
        }
        if (top != null) {
            supportFragmentManager.beginTransaction()
                .detach(top)
                .attach(top)
                .commit()
            toast("已刷新")
        }
    }

    /**
     * 登录成功（弹窗已关）：让底层页面按新登录态刷新一次（2026-12-14）。
     *
     * 为什么必须有：登录从「pushPage 整页」改成「DialogFragment 弹窗」后，
     * 关窗**不会重建底层页面**，于是金刚区的「登录」还写着登录、收藏/历史页的登录按钮还亮着 ——
     * 用户会以为没登上。这里复用已有的刷新通道（[TvRefreshable]）显式通知一次。
     */
    fun onLoginSucceeded() {
        val top = supportFragmentManager.fragments.firstOrNull { !it.isHidden }
        if (top is TvRefreshable) {
            runCatching { top.refreshData() }
        }
        // 首页可能有 Tab（分类/热榜）在内层，交给 HomeFragment.refreshData 自己分流。
        //
        // 另外**必须直接叫首页重拉「近期历史」**（2026-12-15 用户第 7 条：
        // 登录成功后近期历史还是匿名态的内容，要退出应用重进才刷新）：
        // 上面那条只在"当前停着的就是首页"时才会走到，而登录弹窗可能盖在
        // 详情/片库等二级页上 —— 那时 top 是二级页，首页的近期历史没人刷。
        homeFragment?.reloadRecentForAccountChange()
    }

    /** 各页面「刷新」入口（设置抽屉用）；没实现的页面退回重建视图 */
    interface TvRefreshable {
        fun refreshData()
    }

    /** 冷启动时盖上品牌首屏（只在"新开一次应用"时用，从后台切回来不盖） */
    private fun showBrandSplash() {
        if (brandSplash != null) return
        val root = findViewById<android.view.ViewGroup>(android.R.id.content) ?: return
        val splash = BrandSplashView(this)
        root.addView(
            splash,
            android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        brandSplash = splash
        // 超时兜底：8 秒内没收到"内容就绪"就强制淡出，绝不让用户卡在启动画面上
        splash.postDelayed({ dismissBrandSplash() }, BRAND_SPLASH_TIMEOUT_MS)
    }

    /** 收起品牌首屏（幂等：内容就绪与超时兜底可能同时触发） */
    fun dismissBrandSplash() {
        val splash = brandSplash ?: return
        brandSplash = null
        splash.fadeOutAndRemove()
    }

    override fun onExitApp() { finishAffinity() }

    /**
     * 检查更新 —— 原生壳没有自升级通道(下载/安装走 web 壳的 UpdateChecker),
     * 这里只查服务端最新版本并如实告知, 与抽屉化之前的全页设置页行为一致。
     */
    override fun onCheckUpdate() {
        lifecycleScope.launch {
            val text = runCatching { ServiceLocator.repository.latestVersion() }
                .fold(
                    onSuccess = { v ->
                        "最新版本 ${v.versionName} (${v.versionCode})" + if (v.force) " · 强制更新" else ""
                    },
                    onFailure = { "检查失败：${it.message ?: "网络异常"}" }
                )
            JcDialog.message(this@NativeShellActivity)
                .title("检查更新")
                .message(text)
                .confirmButton("知道了")
                .show()
        }
    }

    /** 设备诊断 —— 共用 core 的一份实现(单包双壳同一套字段与判定, 细则 §5.1) */
    override fun onDeviceDiagnostics() {
        JcDeviceDiagnostics.show(this)
    }

    /**
     * 站点地址编辑 —— 原生壳的**唯一**站点切换入口(低配机跑不了 web 壳,
     * 之前的实现只是提示"请去 web 壳改", 等于把入口关了)。
     * 保存走 ServiceLocator.setServer, 它会同时写 TokenStore 与壳层共享 prefs,
     * 保证切壳模式后两壳加载的是同一个站点。
     * 2026-10-29 解耦: 这里只改"页面站点地址"; 安卓自身接口域由构建注入
     * (JEROCINE_API_BASE), 不随本入口漂移。
     */
    override fun onServerUrlEdit() {
        // 弹窗与归一化都在 core 的 JcServerUrlPrompt(两壳同一份); 本壳回调只做持久化+反馈
        JcServerUrlPrompt.show(this, ServiceLocator.serverBase) { url ->
            runCatching { ServiceLocator.setServer(url) }
                .onSuccess { toast("已保存：${ServiceLocator.serverBase}") }
                .onFailure { toast(it.message ?: "保存失败") }
        }
    }

    override fun getServerUrl(): String = ServiceLocator.serverBase

    override fun onAccountAction() {
        if (ServiceLocator.isLoggedIn) {
            ServiceLocator.saveToken(null)
            GlassToast.show(this, "已退出登录")
        } else {
            openLogin()
        }
    }

    override fun getAccountInfo(): JcSettingsDrawer.AccountInfo {
        // 文案拼装一律走 core 的工厂(AccountInfo.loggedIn/loggedOut) —— 两壳账号行必须同源,
        // 否则同一个抽屉在两种模式下显示不同的字。这里只喂"登录态 + 昵称"。
        // 原生壳自登录有昵称; web 壳登录只存了 token(昵称在前端 localStorage) ⇒ 传空退回"已登录"。
        return if (ServiceLocator.isLoggedIn) {
            JcSettingsDrawer.AccountInfo.loggedIn(ServiceLocator.tokenStore.userName ?: "")
        } else {
            JcSettingsDrawer.AccountInfo.loggedOut()
        }
    }

    override fun hasDisplayMode(): Boolean = false
    override fun onCycleDisplayMode() {}
    override fun getDisplayModeLabel(): String = ""

    // ---- 减少动效(原生壳特有; 抽屉里的唯一入口) ----
    override fun hasMotionRow(): Boolean = true
    override fun getMotionLabel(): String =
        // 自动档要显示解析出的实际档位（用户：看不出自动用的是哪种 UI）
        reduceMotionLabelWithTier(
            com.jerocine.player.ui.JcVisual.currentMotionMode(),
            liteTier = com.jerocine.player.ui.JcVisual.currentTier() ==
                com.jerocine.shell.motion.VisualTier.LITE,
        )

    /** 三档循环: 自动 → 减少 → 完整 → 自动; 与全页设置页的三选一写的是同一个键 */
    override fun onCycleMotion() {
        val next = when (com.jerocine.player.ui.JcVisual.currentMotionMode()) {
            "on" -> "off"
            "off" -> "auto"
            else -> "on"
        }
        com.jerocine.player.ui.JcVisual.setMotionMode(next)
        // toast 与抽屉行用同一套文案（审查发现：原先 toast 少了档位后缀，
        // 切到「自动」时提示「自动」而抽屉显示「自动 · 精简（LITE）」，两处口径不一）
        toast("动画已设为" + reduceMotionLabelWithTier(
            next,
            liteTier = com.jerocine.player.ui.JcVisual.currentTier() ==
                com.jerocine.shell.motion.VisualTier.LITE,
        ))
    }

    override fun toast(msg: String) {
        // 玻璃 Toast（player-core 的公共组件）
        GlassToast.show(this, msg)
    }

    override fun onDestroy() {
        JerocinePlayer.config().setCallback(null)
        super.onDestroy()
    }

    private fun handlePlayerEvent(name: String, payload: org.json.JSONObject) {
        if (name == "skipSettingChanged") {
            handleSkipSettingChanged(payload)
            return
        }
        // 直播频道切换(2026-11-07 用户拍板): 独立分支, 只写本地「直播最后观看」,
        // 不进 isPlayerHistoryEvent 影片历史链路。sourceId/index 合法性不做前置判断 ——
        // 由 LiveLastViewed.decode 兜底(sourceId<=0 / index<0 读不回)。
        if (name == "liveChannelChange") {
            LiveLastViewed.write(
                LiveLastViewedStore.open(this),
                LiveLastViewed.Selection(
                    sourceId = payload.optLong("sourceId"),
                    index = payload.optInt("channelIndex"),
                    sourceName = payload.optString("sourceName"),
                    channelName = payload.optString("channelName"),
                    ts = payload.optLong("ts", System.currentTimeMillis()),
                ),
            )
            return
        }
        if (!isPlayerHistoryEvent(name)) return
        val mid = payload.optString("filmId").toLongOrNull() ?: return
        val source = payload.optString("source", "")
        val episode = payload.optInt("episodeIndex", 0)
        val progress = payload.optDouble("position", 0.0).toInt().coerceAtLeast(0)
        val duration = payload.optDouble("duration", 0.0).toInt().coerceAtLeast(0)
        // P0-3c: 集身份（原生播放器按当前源集名算出）—— 供服务端续播定位；空串不会覆盖已存身份
        val epid = payload.optString("epid", "")
        if (!ServiceLocator.isLoggedIn) {
            ServiceLocator.tokenStore.updateLocalHistory(
                mid = mid,
                source = source,
                episodeIndex = episode,
                progress = progress.toDouble(),
                duration = duration.toDouble(),
                epid = epid,
            )
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            ServiceLocator.userRepository.upsertHistory(
                HistoryReq(
                    mid = mid,
                    playFrom = source,
                    episode = episode,
                    progress = progress,
                    duration = duration,
                    epid = epid,
                ),
            )
        }
    }

    private fun handleSkipSettingChanged(payload: org.json.JSONObject) {
        val mid = payload.optString("filmId").toLongOrNull() ?: return
        val intro = payload.optInt("intro", 0).coerceAtLeast(0)
        val outro = payload.optInt("outro", 0).coerceAtLeast(0)
        ServiceLocator.tokenStore.saveLocalSkipSetting(mid, intro, outro)
        if (!ServiceLocator.isLoggedIn) return
        lifecycleScope.launch(Dispatchers.IO) {
            ServiceLocator.userRepository.saveSkipSetting(mid, intro, outro)
        }
    }

    private companion object {
        /** 首页首帧挂完再弹，避免压空窗口 */
        const val RESUME_PROMPT_DELAY_MS = 600L
        /** 远程历史轮询间隔 */
        const val RESUME_PROMPT_POLL_MS = 250L

        /**
         * 品牌首屏的兜底时长（2026-12-15）。
         * 8 秒：正常冷启动 1~2 秒就收到"内容就绪"；如实打实没网，也不该让用户盯着首屏。
         */
        const val BRAND_SPLASH_TIMEOUT_MS = 8_000L
    }
}
