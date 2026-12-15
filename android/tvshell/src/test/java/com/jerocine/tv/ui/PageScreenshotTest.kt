package com.jerocine.tv.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.jerocine.tv.R
import com.jerocine.tv.ui.view.DetailChips
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 页面像素截图（2026-12-08，Roborazzi）。
 *
 * 补的是几何断言补不上的那一层：配色、渐变方向、圆角、字重、层级压叠 ——
 * 这些只有把 View 真渲染成 PNG 才看得见。
 *
 * 与 [AllPagesLayoutTest] 的分工：
 * - 那边量尺寸（能在失败信息里直接说出「差 11dp」）；
 * - 这边出图（供人眼与上一版基线比对）。
 *
 * 渲染方式：`@GraphicsMode(NATIVE)` 让 Robolectric 走真实图形栈（Skia），
 * 否则只会画出一片空白矩形。基准视口 960×540dp = 1080p TV。
 *
 * 出图位置：`tvshell/build/screenshots/<页面名>.png`。
 * 生成命令：`./gradlew :tvshell:recordRoborazziDebug`
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
class PageScreenshotTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val screenW = 960 * 2
    private val screenH = 540 * 2

    /**
     * 把页面推到「有数据、正在显示」的状态再截图。
     *
     * 与几何体检同口径：多数页面默认是 loading/content/error 互斥三态，
     * 直接截会把 content 截成空白；空 TextView 的 wrap_content 宽度也是 0。
     */
    private fun prepareForRender(root: View) {
        fun walk(v: View) {
            val idName = runCatching { v.resources.getResourceEntryName(v.id) }.getOrNull()
            // 截图要的是「有数据的正常页面」，不是三态叠加。
            // 几何体检（AllPagesLayoutTest）需要把所有互斥态都展开才能量尺寸，
            // 但截图如果把 loading/error 也显示出来，就会出现「示例文本 + 重试」
            // 压在正常内容上——那是测试假象，不是真实界面。
            if (idName != null && HIDDEN_IN_SHOT.containsMatchIn(idName)) {
                v.visibility = View.GONE
                return
            }
            v.visibility = View.VISIBLE
            if (v is android.widget.TextView && v.text.isNullOrEmpty()) {
                v.text = "示例文本"
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
    }

    /** 截图时隐藏的状态位（骨架/转圈/错误/重试/空态提示） */
    private val HIDDEN_IN_SHOT = Regex("(skeleton|progress|error|retry|message)")


    /**
     * 把已经 measure/layout 过的 View 画进 Bitmap 再落盘。
     *
     * 为什么不直接用 `View.captureRoboImage`：那个扩展内部要求 `view.context` 能拿到
     * Activity（要读窗口信息），而这里用的是 Application context inflate 的游离布局，
     * 会抛 "View should have Activity"。走 Bitmap 版本既绕开这个限制，
     * 在 `@GraphicsMode(NATIVE)` 下同样是真实 Skia 渲染，不是空白占位。
     */
    private fun capture(v: View, name: String) {
        val w = v.measuredWidth.coerceAtLeast(1)
        val h = v.measuredHeight.coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        bmp.captureRoboImage("build/screenshots/$name.png", RoborazziOptions())
    }

    private fun renderPage(name: String, layoutId: Int) {
        val root = LayoutInflater.from(context).inflate(layoutId, null, false)
        prepareForRender(root)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(screenW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        capture(root, name)
    }

    private fun renderItem(name: String, layoutId: Int, widthPx: Int) {
        val root = LayoutInflater.from(context).inflate(layoutId, null, false)
        prepareForRender(root)
        if (root.layoutParams == null) {
            root.layoutParams = ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        root.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.AT_MOST),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        capture(root, name)
    }

    @Test
    fun `首页`() = renderPage("01-首页", R.layout.fragment_home)

    @Test
    fun `首页双面板`() = renderItem("02-首页双面板", R.layout.item_home_section, screenW)

    @Test
    fun `首页头部 hero`() = renderItem("03-首页hero", R.layout.item_home_dashboard_header, screenW)

    @Test
    fun `详情页`() = renderPage("04-详情页", R.layout.fragment_detail)

    @Test
    fun `分类库`() = renderPage("05-分类库", R.layout.fragment_category_library)

    @Test
    fun `分类页`() = renderPage("06-分类页", R.layout.fragment_category)

    @Test
    fun `搜索页`() = renderPage("07-搜索页", R.layout.fragment_search)

    @Test
    fun `历史页`() = renderPage("08-历史页", R.layout.fragment_history)

    @Test
    fun `收藏页`() = renderPage("09-收藏页", R.layout.fragment_favorites)

    @Test
    fun `热榜页`() = renderPage("10-热榜页", R.layout.fragment_hot_board)

    @Test
    fun `演员页`() = renderPage("11-演员页", R.layout.fragment_actor)

    @Test
    fun `登录页`() = renderPage("12-登录页", R.layout.fragment_login)

    @Test
    fun `账号引导页`() = renderPage("13-账号引导页", R.layout.fragment_account_guide)

    @Test
    fun `海报卡`() = renderFilmCard("20-海报卡")

    /**
     * 详情页 chips + 元信息 + 按钮（真实数据渲染）。
     *
     * 为什么单列一条：`04-详情页` 是纯 inflate，chips/元信息由 Fragment 在 bind 时填充，
     * 截图里只能看到占位文字 —— 那样等于没验「评分琥珀底 / 首项品牌渐变 / 标签 muted」。
     * 这里直接调用 [DetailChips]，把 web 对齐的三个视觉点渲染出来。
     */
    @Test
    fun `详情页chips与元信息`() {
        val root = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B0B0F.toInt())
            setPadding(48, 32, 48, 32)
        }
        val chips = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
        }
        root.addView(chips)
        DetailChips.populateTags(chips, DetailChips.scoreText(8.7), listOf("2026", "大陆综艺", "中国大陆", "真人秀"))

        val meta = android.widget.TextView(context).apply {
            setTextColor(0xFFC8CEDB.toInt())
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 30f)
            text = DetailChips.buildMeta(
                context,
                listOf(
                    com.jerocine.shell.vm.DetailTvMeta("状态", "更新至20261211期"),
                    com.jerocine.shell.vm.DetailTvMeta("语言", "汉语普通话"),
                    com.jerocine.shell.vm.DetailTvMeta("导演", "张三 / 李四"),
                ),
            )
        }
        (meta.layoutParams as? android.widget.LinearLayout.LayoutParams)?.topMargin = 24
        root.addView(meta, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = 24 })

        root.measure(
            View.MeasureSpec.makeMeasureSpec(screenW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.AT_MOST),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        capture(root, "24-详情chips与元信息")
        assertTrue("chips 行必须渲染出评分与标签", chips.childCount == 5)
    }

    /** 源 chip（含集数角标，选中态品牌渐变）与集格（当前集渐变）—— 对齐 web 源条/集格 */
    @Test
    fun `详情页源chip与集格`() {
        val row = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF0B0B0F.toInt())
            setPadding(48, 24, 48, 24)
        }
        // 源 chip：未选中两个 + 选中一个（带角标）
        listOf(
            Triple("bf", "21", false),
            Triple("lz", "42", true),
            Triple("HD(md)", "41", false),
        ).forEach { (name, count, selected) ->
            val v = LayoutInflater.from(context).inflate(R.layout.item_detail_source, row, false)
            v.findViewById<android.widget.TextView>(R.id.detail_choice_label).text = name
            v.findViewById<android.widget.TextView>(R.id.detail_choice_badge).apply {
                text = count
                visibility = View.VISIBLE
            }
            v.isSelected = selected
            (v.layoutParams as? android.widget.LinearLayout.LayoutParams)?.let { it.marginEnd = 12 }
            row.addView(v)
        }
        // 集格：一个当前集 + 两个普通
        val eps = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF0B0B0F.toInt())
            setPadding(48, 12, 48, 24)
        }
        listOf("20261022..." to true, "20261023..." to false, "20261029上" to false).forEach { (label, cur) ->
            val cell = LayoutInflater.from(context).inflate(R.layout.item_detail_episode, eps, false)
                as android.widget.TextView
            cell.text = label
            cell.isSelected = cur
            cell.layoutParams = android.widget.LinearLayout.LayoutParams(0, cell.layoutParams.height, 1f)
                .apply { marginEnd = 8 }
            eps.addView(cell)
        }

        val root = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B0B0F.toInt())
        }
        root.addView(row)
        root.addView(eps)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(screenW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.AT_MOST),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        capture(root, "25-详情源chip与集格")
        assertTrue("三个源 chip 都要渲染", row.childCount == 3)
    }

    @Test
    fun `分类库卡片`() = renderFilmCard("21-分类库卡片")

    /**
     * 带真实数据的影片卡 —— 用来目检 web 三处角标是否落位：
     * 左上热度榜位、右上评分、封面底部「更新至 N 集」。
     *
     * 现在走组件本身 [JcFilmCard.bind]，用真实的 Card 数据驱动 ——
     * 这样测到的就是「组件真渲染」，而不是手工摆几个 TextView。
     */
    @Test
    fun `海报卡带角标`() {
        val parent = android.widget.FrameLayout(context)
        val card = com.jerocine.tv.ui.view.JcFilmCard.create(parent)
        card.bind(
            com.jerocine.shell.data.Card(
                mid = 1,
                name = "一切如你所见",
                cover = "",
                year = 2026,
                area = "大陆",
                state = "",
                remarks = "更新至 20 集",
                dbScore = 8.1,
                hotRank = 3,
            ),
        )
        // 3 列场景的真实列宽：960dp 屏、48dp 边距、20dp 面板间距、18dp 面板内距、12dp 卡片间距
        val colPx = (((960 - 48 * 2 - 20 * 2) / 2 - 18 * 2 - 12 * 2) / 3) * 2
        card.setColumnWidth(colPx)
        renderIntoWrapper(card, colPx, "23-海报卡角标")
    }

    /** 渲染一张卡片组件（供「海报卡」「分类库卡片」两处截图复用） */
    private fun renderFilmCard(name: String) {
        val parent = android.widget.FrameLayout(context)
        val card = com.jerocine.tv.ui.view.JcFilmCard.create(parent)
        card.bind(
            com.jerocine.shell.data.Card(
                mid = 1,
                name = "示例影片",
                cover = "",
                year = 2026,
                area = "大陆",
                remarks = "全 40 集",
                dbScore = 9.2,
                hotRank = 1,
            ),
        )
        val colPx = 116 * 2
        card.setColumnWidth(colPx)
        renderIntoWrapper(card, colPx, name)
    }

    /** 量好、垫底色、截图（卡片组件本身无背景，透明区在 RGB 合成里会泛白） */
    private fun renderIntoWrapper(card: View, widthPx: Int, name: String) {
        card.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.AT_MOST),
        )
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val wrapper = android.widget.FrameLayout(context)
        wrapper.setBackgroundColor(0xFF0B0B0F.toInt())
        wrapper.addView(card)
        wrapper.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(card.measuredHeight, View.MeasureSpec.EXACTLY),
        )
        wrapper.layout(0, 0, wrapper.measuredWidth, wrapper.measuredHeight)
        assertTrue("卡片应有非零高度", card.measuredHeight > 0)
        capture(wrapper, name)
    }

    /**
     * 演职人员圆圈（2026-12-13 第 1 条）。
     *
     * 验三件事：圈内 2×2 排布（名字 4 字能塞进 68dp 圆）、姓名哈希取渐变、
     * 圈下角色标签。这些用几何断言看不出来，只能看图。
     */
    @Test
    fun `演职人员圆圈`() {
        val row = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF0B0B0F.toInt())
            setPadding(24, 24, 24, 24)
        }
        val adapter = com.jerocine.tv.ui.view.ActorChipAdapter {}
        adapter.submitList(
            listOf(
                com.jerocine.tv.ui.view.ActorPerson("张艺谋", "导演"),
                com.jerocine.tv.ui.view.ActorPerson("黄渤", "主演"),
                com.jerocine.tv.ui.view.ActorPerson("欧阳娜娜", "主演"),
                com.jerocine.tv.ui.view.ActorPerson("Christopher Nolan", "导演"),
            ),
        )
        val rv = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
            this.adapter = adapter
        }
        row.addView(
            rv,
            android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        row.measure(
            View.MeasureSpec.makeMeasureSpec(screenW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.AT_MOST),
        )
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)
        // RecyclerView 在 measure 后才有 child，补一次布局让它把条目摆出来
        rv.measure(
            View.MeasureSpec.makeMeasureSpec(row.measuredWidth - 48, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.AT_MOST),
        )
        rv.layout(0, 0, rv.measuredWidth, rv.measuredHeight)
        row.measure(
            View.MeasureSpec.makeMeasureSpec(screenW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.AT_MOST),
        )
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)
        capture(row, "26-演职人员圆圈")
    }

    /** 片库加载态（CATALOG 骨架）：左栏筛选 + 右栏海报网格，用来目检「占位是否像真实版式」 */
    @Test
    fun `骨架屏片库`() {
        val v = com.jerocine.tv.ui.view.SkeletonView(context)
        v.setMode(com.jerocine.tv.ui.view.SkeletonView.Mode.CATALOG)
        v.visibility = View.VISIBLE
        v.measure(
            View.MeasureSpec.makeMeasureSpec(screenW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.AT_MOST),
        )
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val wrapper = android.widget.FrameLayout(context)
        wrapper.setBackgroundColor(0xFF0B0B0F.toInt())
        wrapper.addView(v)
        wrapper.measure(
            View.MeasureSpec.makeMeasureSpec(screenW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.EXACTLY),
        )
        wrapper.layout(0, 0, screenW, screenH)
        capture(wrapper, "26-骨架屏片库")
        assertTrue("片库骨架应有内容高度", v.measuredHeight > 0)
    }

    @Test
    fun `骨架屏首页`() {
        val v = com.jerocine.tv.ui.view.SkeletonView(context)
        v.setMode(com.jerocine.tv.ui.view.SkeletonView.Mode.ROWS)
        // SkeletonView init 里 visibility = GONE（真实场景由 fragment 控制显隐），
        // 测试若不给 VISIBLE，画出来就是一片纯黑 —— 等于没测。
        v.visibility = View.VISIBLE
        v.measure(
            View.MeasureSpec.makeMeasureSpec(screenW - 96, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.AT_MOST),
        )
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        // 骨架屏本身无背景色，透明区域在 RGB 合成里会泛白；垫一层页面底色才是真机观感
        val wrapper = android.widget.FrameLayout(context)
        // jc_bg 定义在 player-core（本模块 R 里没有），测试内直接取同值
        wrapper.setBackgroundColor(0xFF0B0B0F.toInt())
        wrapper.addView(v)
        wrapper.measure(
            View.MeasureSpec.makeMeasureSpec(v.measuredWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(v.measuredHeight, View.MeasureSpec.EXACTLY),
        )
        wrapper.layout(0, 0, wrapper.measuredWidth, wrapper.measuredHeight)
        capture(wrapper, "22-骨架屏")
        assertTrue("骨架屏应有非零高度", v.measuredHeight > 0)
    }

    /**
     * 网格骨架（分类库 / 搜索）：验证 item5 的「占位卡尺寸与位置要和真实卡片对齐」。
     * 4 列，每列宽由自身实测宽反算，卡片整高走 PosterMetrics —— 与真实列表同源。
     */
    @Test
    fun `骨架屏网格`() {
        val v = com.jerocine.tv.ui.view.SkeletonView(context)
        v.gridColumns = 4
        v.setMode(com.jerocine.tv.ui.view.SkeletonView.Mode.GRID)
        v.visibility = View.VISIBLE
        v.measure(
            View.MeasureSpec.makeMeasureSpec(screenW - 96, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.AT_MOST),
        )
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        assertTrue("网格骨架应有非零高度", v.measuredHeight > 0)

        val wrapper = android.widget.FrameLayout(context)
        wrapper.setBackgroundColor(0xFF0B0B0F.toInt())
        wrapper.addView(v)
        wrapper.measure(
            View.MeasureSpec.makeMeasureSpec(v.measuredWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(v.measuredHeight, View.MeasureSpec.EXACTLY),
        )
        wrapper.layout(0, 0, wrapper.measuredWidth, wrapper.measuredHeight)
        capture(wrapper, "24-骨架屏网格")
    }
}
