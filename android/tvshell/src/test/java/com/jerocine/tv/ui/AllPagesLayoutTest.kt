package com.jerocine.tv.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import com.jerocine.tv.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 全页面 UI 体检（2026-12-08）。
 *
 * 覆盖 tvshell 全部 23 个布局（11 个页面 + 1 个 Activity + 13 个 item）；
 * 2026-12-12 起 item_category_poster 与 item_poster 都已删除（卡片改为 JcFilmCard 组件），故 item 数由 14 降为 12。
 * 在 JVM 里真实 inflate → measure → layout，一次性把「所有页面」跑一遍。
 *
 * 为什么值得跑：这是唯一能在没有真机的情况下，把**每个页面**都真正布局一次的手段。
 * Paparazzi 出不了图（compileSdk 36 不支持），而「布局炸了 / 控件塌成 0 高 /
 * 内容被父容器裁掉」这些问题不需要看像素也能抓。
 *
 * 三类断言（都刻意留了白名单，避免误报）：
 * 1. **能 inflate**：资源/样式/自定义 View 实例化不出错；
 * 2. **不塌陷**：关键控件在页面根布局下必须被测量出非零尺寸；
 * 3. **不越界**：直接子 View 不得超出父容器边界（可溢出容器白名单除外）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
class AllPagesLayoutTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    /** 1080p TV：960×540dp @ xhdpi(2x) */
    private val screenW = 960 * 2
    private val screenH = 540 * 2

    private fun inflate(id: Int): View =
        LayoutInflater.from(context).inflate(id, null, false)

    /**
     * 把页面推到「有数据、正在显示」的状态再测量。
     *
     * 为什么必须这么做：多数页面默认是占位/互斥三态（loading / content / error 各自 gone），
     * 直接量会把「默认隐藏的 content」测成 0×0，报一堆假阳性。而真实运行时有数据，
     * 这些控件是显示的 —— 测试要模拟的是那个状态。
     *
     * 同时给空 TextView 填占位文本：`wrap_content` 的空文本宽度必然是 0，
     * 不填文本就断言宽度等于在考查「空字符串有多宽」，对布局校验没有意义。
     */
    private fun prepareForRender(root: View) {
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) v.visibility = View.VISIBLE
            if (v is android.widget.TextView && v.text.isNullOrEmpty()) {
                v.text = "示例文本"
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
    }

    private fun measureLayout(
        v: View,
        w: Int = screenW,
        h: Int = screenH,
        exactHeight: Boolean = true,
    ): View {
        v.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(
                h,
                if (exactHeight) View.MeasureSpec.EXACTLY else View.MeasureSpec.AT_MOST,
            ),
        )
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return v
    }

    // ---------------------------------------------------------------- 页面清单

    /** 页面布局 → 该页「可见时必须占位」的关键控件（不含默认 gone 的状态位） */
    private val pages: List<Pair<Int, List<Int>>> = listOf(
        R.layout.activity_native_shell to listOf(R.id.page_container),
        // 顶栏已抽成 JcTopBar 组件：导航/搜索/历史/收藏/设置不再在 fragment_home.xml 里，
        // 页面级只校验「列表 + 顶栏容器」；组件内部控件由 ui_smoke 截图与 token 守卫覆盖。
        R.layout.fragment_home to listOf(R.id.home_sections, R.id.home_top_bar),
        R.layout.fragment_detail to listOf(
            R.id.detail_content, R.id.detail_poster, R.id.detail_title,
            R.id.detail_meta, R.id.detail_actor_strip,
        ),
        R.layout.fragment_search to listOf(
            R.id.search_controls, R.id.search_back, R.id.search_query,
            R.id.search_keyboard, R.id.search_results_panel, R.id.search_results,
        ),
        R.layout.fragment_history to listOf(
            R.id.history_list, R.id.history_back, R.id.history_subtitle,
        ),
        R.layout.fragment_favorites to listOf(
            R.id.favorites_list, R.id.favorites_back, R.id.favorites_subtitle,
        ),
        // 热榜 / 分类页的顶部导航栏已删除（2026-12-14）：这两页只作为首页内容区的 Tab，
        // 导航条由首页的 JcTopBar 统一持有，页面内不再自带一条
        R.layout.fragment_hot_board to listOf(
            R.id.hot_board_grid,
        ),
        // 演员页：筛选行已并入网格首项（FacetHeaderAdapter），年份维度去掉
        R.layout.fragment_actor to listOf(
            R.id.actor_title, R.id.actor_grid, R.id.actor_back,
        ),
        R.layout.fragment_category to listOf(
            R.id.category_list,
        ),
        R.layout.fragment_category_library to listOf(
            R.id.category_library_split, R.id.category_library_filters,
            R.id.category_library_list, R.id.category_library_back,
            R.id.category_library_title,
        ),
        R.layout.fragment_login to listOf(
            R.id.login_back, R.id.login_status, R.id.login_qr, R.id.login_code,
        ),
        R.layout.fragment_account_guide to listOf(
            R.id.guide_subtitle, R.id.guide_line_a, R.id.guide_line_b, R.id.guide_site, R.id.guide_back,
        ),
    )

    /** 所有 item 布局（列表行/卡片/筛选块）—— 宽度按真实使用场景给，不能一律按整屏宽 */
    private data class ItemSpec(val id: Int, val widthPx: Int, val keys: List<Int> = emptyList())

    private val items: List<ItemSpec> = listOf(
        // 海报卡：真实是 4~6 列网格里的一列（116dp = 232px @xhdpi）
        // 分类库卡：4 列，1920px 内宽减 4 个 10dp 边距后的一列
        // 首页双面板：占满整行
        ItemSpec(R.layout.item_home_section, screenW, listOf(R.id.home_panel_left, R.id.home_panel_right)),
        ItemSpec(R.layout.item_home_dashboard_header, screenW, listOf(R.id.home_hero, R.id.home_recent_panel)),
        ItemSpec(R.layout.item_home_nav, 264),
        ItemSpec(R.layout.item_actor_chip, 240),
        // 演员页筛选：chip 与「筛选行」头部（后者是横向 RecyclerView，宽度给整屏）
        ItemSpec(R.layout.item_actor_facet_chip, 160),
        ItemSpec(R.layout.item_actor_facets_header, screenW),
        ItemSpec(R.layout.item_category_filter_chip, 240),
        // 2026-12-15：左栏最终形态 = 每组一个 item（标题 + JcFlowLayout 流式胶囊），
        // 胶囊宽度随文字（wrap_content + minWidth），不再用定宽网格。
        ItemSpec(R.layout.item_category_filter_group_flow, screenW),
        ItemSpec(R.layout.item_category_filter_chip_flow, 240),
        ItemSpec(R.layout.item_category_header, screenW),
        ItemSpec(R.layout.item_detail_choice, 240),
        ItemSpec(R.layout.item_detail_source, 240),
        ItemSpec(R.layout.item_detail_episode, 176),
        ItemSpec(R.layout.item_tv_key, 144),
    )

    // ---------------------------------------------------------------- 1. 能 inflate

    @Test
    fun `全部页面与 item 布局都能 inflate - 资源或自定义 View 出错即失败`() {
        val all = pages.map { it.first } + items.map { it.id }
        // 与 res/layout 目录实际文件数对齐：删/加布局时这条会提示清单漏了。
        // 排除 view_*.xml：那是组件内部的 <merge> 骨架（JcFilmCard / JcQuickCard / JcTopBar），
        // 必须由组件自己 inflate 到宿主上，不能独立渲染；它们由组件截图用例覆盖。
        val onDisk = java.io.File("src/main/res/layout").listFiles { f: java.io.File ->
            f.name.endsWith(".xml") && !f.name.startsWith("view_")
        }?.size ?: 0
        assertEquals(
            "清单里的布局数必须等于 res/layout 目录文件数（漏登记或漏删）",
            onDisk,
            all.size,
        )
        for (id in all) {
            val name = context.resources.getResourceEntryName(id)
            val v = runCatching { inflate(id) }
            assertTrue(
                "布局 $name 无法 inflate：${v.exceptionOrNull()?.message}",
                v.isSuccess,
            )
            assertNotNull("布局 $name inflate 结果为 null", v.getOrNull())
        }
    }

    // ---------------------------------------------------------------- 2. 不塌陷

    @Test
    fun `每个页面的关键控件都被测量出非零尺寸`() {
        val problems = mutableListOf<String>()
        for ((layoutId, keys) in pages) {
            val name = context.resources.getResourceEntryName(layoutId)
            val root = inflate(layoutId)
            // 页面布局必须撑满屏幕（match_parent 生效）
            prepareForRender(root)
            measureLayout(root)
            assertTrue(
                "$name 根布局未撑满屏幕：${root.measuredWidth}x${root.measuredHeight}",
                root.measuredWidth == screenW,
            )
            for (kid in keys) {
                val v = root.findViewById<View?>(kid)
                if (v == null) {
                    problems += "$name 缺少控件 ${context.resources.getResourceEntryName(kid)}"
                    continue
                }
                // 该页面若把这块默认设为 gone，则跳过尺寸检查（状态位由数据决定）
                if (v.visibility == View.GONE) continue
                if (v.measuredWidth <= 0 || v.measuredHeight <= 0) {
                    problems += "$name 的 ${context.resources.getResourceEntryName(kid)} " +
                        "被塌成 ${v.measuredWidth}x${v.measuredHeight}"
                }
            }
        }
        assertTrue("页面控件塌陷：\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun `每个 item 布局的关键控件非零且不超过给定宽度`() {
        val problems = mutableListOf<String>()
        for (spec in items) {
            val name = context.resources.getResourceEntryName(spec.id)
            val root = inflate(spec.id)
            prepareForRender(root)
            // 根是 TextView 的 item（集格/源/演员等）inflate(null) 后 layoutParams 为 null；
            // 带 marquee/singleLine 的 TextView 在 onMeasure 里会读 mLayoutParams.height，
            // 直接 measure 会 NPE。真实环境里它必然有父容器给的 LayoutParams，这里补一份。
            if (root.layoutParams == null) {
                root.layoutParams = android.view.ViewGroup.LayoutParams(
                    spec.widthPx, android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            }
            // 宽度按真实使用场景给（列表项宽度由父容器决定，不是屏幕宽）
            measureLayout(root, spec.widthPx, screenH, exactHeight = false)
            if (root.measuredWidth > spec.widthPx + 1) {
                problems += "$name 超出给定宽 ${spec.widthPx}：${root.measuredWidth}"
            }
            if (root.measuredHeight > screenH + 1) {
                problems += "$name 高 ${root.measuredHeight} 超过屏幕高 $screenH（在真实宽度 ${spec.widthPx}px 下）"
            }
            for (kid in spec.keys) {
                val v = root.findViewById<View?>(kid)
                if (v == null) {
                    problems += "$name 缺少控件 ${context.resources.getResourceEntryName(kid)}"
                    continue
                }
                if (v.measuredWidth <= 0 || v.measuredHeight <= 0) {
                    problems += "$name 的 ${context.resources.getResourceEntryName(kid)} " +
                        "被塌成 ${v.measuredWidth}x${v.measuredHeight}"
                }
            }
        }
        assertTrue("item 布局存在问题：\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    // ---------------------------------------------------------------- 真机视口

    /**
     * 真机视口（853×394dp，M786BC @520dpi）下页面不得横向越界。
     *
     * 为什么单列一条：设计基准是 960×540dp，而真机窄 13%、矮 27%。
     * 首页工具条在三段式（品牌 + 导航 + 5 个操作）之后宽度接近临界，
     * 只在 960 基准上测会漏掉这类「刚好挤爆」的问题。
     *
     * ⚠️ 已知局限（如实记录）：Robolectric 对中文字形的宽度量测不可靠（实测首页品牌字
     * 只量到 10px，而真渲染截图里约 270px）。因此这条断言能抓「固定尺寸撑爆」，
     * 抓不到「中文文本撑爆」——后者仍需真机或人工按字宽估算。
     */
    @Test
    fun `真机窄视口下页面不横向越界`() {
        val realW = 853 * 2   // xhdpi
        val realH = 394 * 2
        val problems = mutableListOf<String>()
        for ((layoutId, _) in pages) {
            val name = context.resources.getResourceEntryName(layoutId)
            val root = inflate(layoutId)
            prepareForRender(root)
            root.measure(
                View.MeasureSpec.makeMeasureSpec(realW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(realH, View.MeasureSpec.EXACTLY),
            )
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            // 递归：工具条的越界在孙辈（品牌/导航/操作按钮都在 LinearLayout 里），
            // 只看根的直接子级会漏掉。
            fun walk(v: View, path: String, originX: Int) {
                if (v.visibility == View.GONE) return
                val absRight = originX + v.right
                if (absRight > realW + 1) {
                    val id = runCatching { context.resources.getResourceEntryName(v.id) }
                        .getOrDefault(v.javaClass.simpleName)
                    problems += "$name 的 $path/$id 右边界 ${absRight}px > 视口 ${realW}px"
                }
                if (v is ViewGroup) {
                    for (i in 0 until v.childCount) walk(v.getChildAt(i), path, originX + v.left)
                }
            }
            walk(root, "", 0)
        }
        assertTrue(
            "真机窄视口越界：" + problems.joinToString(" | "),
            problems.isEmpty(),
        )
    }

    /** 工具条在真机窄视口下的实际几何（只做记录，越界由上一条断言负责） */
    @Test
    fun `真机工具条几何自检`() {
        val realW = 853 * 2
        val root = inflate(R.layout.fragment_home)
        prepareForRender(root)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(realW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(394 * 2, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        // 按 id 取（2026-12-14）：首页根下新增了内容区宿主 home_tab_host，
        // 「第二个子元素就是工具条」这个下标假设不再成立。
        val bar = root.findViewById<ViewGroup>(R.id.home_top_bar)
            ?: error("首页布局里找不到 home_top_bar")
        val sb = StringBuilder("工具条可用宽 ${realW}px：")
        for (i in 0 until bar.childCount) {
            val c = bar.getChildAt(i)
            val id = runCatching { context.resources.getResourceEntryName(c.id) }
                .getOrDefault(c.javaClass.simpleName)
            sb.append(" [").append(id).append(' ').append(c.left).append('-').append(c.right).append(']')
        }
        println(sb)
        assertTrue("工具条应有子元素", bar.childCount > 0)
        assertTrue("工具条总宽不应超过视口", bar.right <= realW + 1)
    }

    // ---------------------------------------------------------------- 数值体检报告

    /**
     * 把各页面关键几何量写成一份清单（`tvshell/build/ui-geometry-report.txt`）。
     *
     * 这个用例**不做断言**，只负责把真实测量值落盘。原因：「UI 难不难看」是观感问题，
     * 断言锁不住；但「hero 到底占了几成屏、面板里卡片多宽多高、页边距多少」
     * 这些是可以量化、也值得人眼复核一遍的数字。
     */
    @Test
    fun `输出各页几何清单 - 供人眼核对观感`() {
        val sb = StringBuilder()
        sb.appendLine("基准视口 960x540dp @xhdpi = ${screenW}x${screenH}px（1dp = 2px）")
        sb.appendLine()

        fun px(v: Int) = "${v}px(${v / 2}dp)"

        for ((layoutId, _) in pages) {
            val name = context.resources.getResourceEntryName(layoutId)
            val root = inflate(layoutId)
            prepareForRender(root)
            measureLayout(root)
            sb.appendLine("== $name ${root.measuredWidth}x${root.measuredHeight} ==")
            reportTree(root, sb, 0) { px(it) }
            sb.appendLine()
        }
        val f = java.io.File("build/ui-geometry-report.txt")
        f.parentFile?.mkdirs()
        f.writeText(sb.toString())
        assertTrue("报告应已生成", f.exists() && f.length() > 0)
    }

    private fun reportTree(v: View, sb: StringBuilder, depth: Int, px: (Int) -> String) {
        if (depth > 4) return
        val id = runCatching { v.context.resources.getResourceEntryName(v.id) }.getOrNull()
        if (id != null || depth == 0) {
            val cls = v.javaClass.simpleName
            sb.appendLine(
                "  ".repeat(depth) + "- " + (id ?: cls) +
                    "  ${px(v.width)} x ${px(v.height)}" +
                    " @(${px(v.left)},${px(v.top)})" +
                    if (v.visibility != View.VISIBLE) " [gone]" else "",
            )
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) reportTree(v.getChildAt(i), sb, depth + 1, px)
    }

    // ---------------------------------------------------------------- 3. 不越界

    /**
     * 子 View 越界检测。
     *
     * 白名单说明（不白名单会一片误报）：
     * - `clipChildren=false` 的容器：焦点放大动画会故意画出边界；
     * - `RecyclerView` / `ScrollView` / `HorizontalScrollView`：内容超出视口是滚动的正常状态；
     * - 带 `layout_margin*` 负值的装饰层（本工程目前没有，留作扩展）。
     */
    @Test
    fun `页面内直接子 View 不越出父容器 - 抓内容被裁切`() {
        val problems = mutableListOf<String>()
        for ((layoutId, _) in pages) {
            val name = context.resources.getResourceEntryName(layoutId)
            val root = inflate(layoutId)
            measureLayout(root)
            checkOverflow(root, name, problems)
        }
        assertTrue("子 View 越界：\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    private fun checkOverflow(parent: View, pageName: String, problems: MutableList<String>) {
        if (parent is ViewGroup && parent !is android.widget.ScrollView &&
            parent !is androidx.recyclerview.widget.RecyclerView &&
            parent !is android.widget.HorizontalScrollView
        ) {
            for (i in 0 until parent.childCount) {
                val c = parent.getChildAt(i)
                if (c.visibility == View.GONE) continue
                // 允许溢出的容器不检查它的子级
                if (!parent.clipChildren) continue
                if (c.right > parent.width + 1 || c.bottom > parent.height + 1 || c.left < -1 || c.top < -1) {
                    val cn = runCatching {
                        parent.context.resources.getResourceEntryName(c.id)
                    }.getOrDefault("无id")
                    problems += "$pageName 中 $cn 越界：" +
                        "l=${c.left} t=${c.top} r=${c.right} b=${c.bottom} " +
                        "父=${parent.width}x${parent.height}"
                }
            }
        }
        if (parent is ViewGroup && parent !is androidx.recyclerview.widget.RecyclerView) {
            for (i in 0 until parent.childCount) {
                checkOverflow(parent.getChildAt(i), pageName, problems)
            }
        }
    }
}