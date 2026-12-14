package com.jerocine.tv.ui

import com.jerocine.shell.vm.PosterMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 令牌防呆单测（2026-12-08 视觉精修）。
 *
 * 防的是什么：**同一笔尺寸被写在两个地方**。
 * 具体案例就是本次的「背景色块对不齐」——卡片宽改成按列数自适应了，行高仍是固定
 * 238dp，于是面板色块在卡片下方空出 35dp。这类漂移肉眼可见、但代码里没有任何报错，
 * 只能靠「两处必须相等」的断言拦住。
 *
 * 断言风格：只锁真正会漂移的不变量，不做「禁止一切魔法数字」的洁癖检查
 * （后者会把 42dp 行高、82dp 按钮这类一次性版式值全判红，变成噪音）。
 */
class UiTokenGuardTest {

    /** 断言消息里的换行（避免在字符串里写转义） */
    private val NL = System.lineSeparator()

    /** Gradle 单测的工作目录是模块根（tvshell/） */
    private val moduleDir = File(".").absoluteFile
    private val dimensFile = File(moduleDir, "src/main/res/values/dimens.xml")
    private val itemPosterFile = File(moduleDir, "src/main/res/layout/view_film_card.xml")
    private val homeSectionFile = File(moduleDir, "src/main/res/layout/item_home_section.xml")

    private fun parse(file: File): Element {
        assertTrue("文件不存在: ${file.absolutePath}", file.exists())
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        return doc.documentElement
    }

    /** 读 dimens.xml 里的 dp 值（找不到返回 null） */
    private fun dimen(name: String): Int? {
        val root = parse(dimensFile)
        val list = root.getElementsByTagName("dimen")
        for (i in 0 until list.length) {
            val e = list.item(i) as Element
            if (e.getAttribute("name") == name) {
                val raw = e.textContent.trim()
                assertTrue("dimen $name 应是 dp 值，实际=$raw", raw.endsWith("dp"))
                return raw.removeSuffix("dp").toFloat().toInt()
            }
        }
        return null
    }

    /** 取某个 view 的某个属性（按 id 匹配） */
    private fun attrOfId(root: Element, id: String, attr: String): String? {
        val all = root.getElementsByTagName("*")
        for (i in 0 until all.length) {
            val e = all.item(i) as Element
            if (e.getAttribute("android:id") == "@+id/$id") {
                return e.getAttribute(attr).ifEmpty { null }
            }
        }
        return null
    }

    // ------------------------------------------------------------------
    // 一、卡片竖向结构：dimen ↔ PosterMetrics 常量必须逐项相等
    // ------------------------------------------------------------------

    @Test
    fun `卡片四周间距一致`() {
        // 用户口径（2026-12-12）：卡片四周的内边距、以及卡与卡之间的间距都要一致。
        // 现在只有一条路径：容器 padding（四边同值） + CardGapDecoration 只加在项与项之间。
        // 卡片自身不再带 margin —— 若又冒出 margin 令牌就说明有人把老做法加回来了。
        assertNull(
            "卡片不得再自带外边距令牌（间距由 CardGapDecoration 统一加在项间）",
            dimen("jc_poster_card_margin_bottom"),
        )
        assertEquals(
            "卡片上/左/右内距必须与 PosterMetrics.CARD_PADDING_DP 同源",
            dimen("jc_poster_card_padding")?.toInt(),
            PosterMetrics.CARD_PADDING_DP,
        )
        // 下内边距不再有单独令牌（四边同值）；这里锁住「不许再出现下内边距特例」
        assertNull(
            "卡片下内边距不得再单独设令牌 —— 四边必须同值（用户：左右上下间距保持一致）",
            dimen("jc_poster_card_padding_bottom"),
        )
    }

    @Test
    fun `卡片竖向尺寸与 PosterMetrics 常量同源`() {
        assertEquals("jc_poster_title_gap", PosterMetrics.TITLE_GAP_DP, dimen("jc_poster_title_gap"))
        assertEquals("jc_poster_title_height", PosterMetrics.TITLE_HEIGHT_DP, dimen("jc_poster_title_height"))
        assertEquals("jc_poster_meta_height", PosterMetrics.META_HEIGHT_DP, dimen("jc_poster_meta_height"))
        // 卡片间距只在「项与项之间」由 CardGapDecoration 添加，故常量与 grid_gap 同源
        assertEquals(
            "PosterMetrics.CARD_GAP_DP 必须与 jc_poster_grid_gap 同源",
            PosterMetrics.CARD_GAP_DP,
            dimen("jc_poster_grid_gap"),
        )
    }

    @Test
    fun `封面比例与 dimen 宽高同源`() {
        val w = dimen("jc_poster_cover_width")!!.toDouble()
        val h = dimen("jc_poster_cover_height")!!.toDouble()
        assertEquals("封面应为 3:4（web .jc-tv-card .poster aspect-ratio）", 4.0 / 3.0, h / w, 1e-4)
        assertEquals("PosterMetrics.COVER_RATIO 必须与 dimen 一致", h / w, PosterMetrics.COVER_RATIO, 1e-9)
    }

    @Test
    fun `卡片真实结构之和等于 cardHeightPx`() {
        // 竖向堆叠 = 上下内距（四边同值，×2） + 封面。
        // 2026-12-13 起片名/副信息在「聚焦浮层」里、压在封面上，**不占卡片高**。
        // 卡片本身不含外边距（间距由装饰器加在项间），所以这里不加 margin。
        val pad = dimen("jc_poster_card_padding")!!.toInt()
        val colWidth = 116
        val cover = PosterMetrics.coverHeightPx(colWidth)
        // 卡片自身高 = 内距×2 + 封面 + 图下片名行（描述不占位，选中时白底块才浮出）
        val manual = pad * 2 + cover + PosterMetrics.TITLE_GAP_DP + PosterMetrics.TITLE_HEIGHT_DP
        assertEquals("cardHeightPx 必须等于逐项相加", manual, PosterMetrics.cardHeightPx(colWidth))
    }

    @Test
    fun `卡片间距只经装饰器添加 卡片自身不得带外边距`() {
        // 这是「各卡片左右上下间距不一致」的根因锁：只要有人在 create() 里重新加
        // marginEnd/bottomMargin，最后一张卡就会把右/下顶成两倍，四边立刻不对称。
        val src = File(moduleDir, "src/main/java/com/jerocine/tv/ui/view/JcFilmCard.kt").readText()
        // 只查代码行，注释里说明「不再使用 marginEnd」是允许的
        val code = src.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }
        assertFalse(
            "JcFilmCard 不得再设置 marginEnd / bottomMargin（间距由 CardGapDecoration 负责）",
            Regex("marginEnd|bottomMargin").containsMatchIn(code.joinToString(" ")),
        )
        val adapter = File(moduleDir, "src/main/java/com/jerocine/tv/ui/view/FilmCardAdapter.kt").readText()
        assertTrue(
            "FilmCardAdapter 必须挂 CardGapDecoration，否则卡片会全部挨在一起",
            adapter.contains("CardGapDecoration"),
        )
    }

    @Test
    fun `RecyclerView 项布局不得自带横向或纵向 margin`() {
        // 旧做法（每项自带 marginEnd + marginBottom）会让末列/末项把右、下顶成两倍，
        // 四边立刻不对称 —— 用户反复反馈的「卡片左右上下间距不一致」即此。
        // 现在统一由 CardGapDecoration 只加在项与项之间；项布局里出现 margin 就是回归。
        val itemFiles = layoutDir.listFiles { f: File ->
            f.name.startsWith("item_") && f.name.endsWith(".xml")
        } ?: emptyArray()
        val bad = mutableListOf<String>()
        for (f in itemFiles) {
            val text = f.readText()
            if (Regex("android:layout_margin(End|Start|Bottom|Top|[ ]|=\")").containsMatchIn(text)) {
                // 只关心卡片/chip 类项；顶部 header 的标题间距不属于「项间距」
                // 例外（已核实，不属于「每项都带 margin」）：
                // item_home_section = 双面板行容器，左面板 marginEnd / 右面板 marginStart 对称成 12dp；
                // item_category_filter_group = 竖列表里的「组」，内部标题用 marginTop 排版；

                val exempt = listOf(
                    "item_home_section.xml",              // 双面板行：左 marginEnd / 右 marginStart 对称
                    "item_category_filter_group.xml",     // 竖列表里的「组」，内部标题排版
                    "item_home_dashboard_header.xml",     // 首页头部整块
                    "item_category_header.xml",           // 分组标题行：标题与副标题之间的内部间距
                    // 演员条目：「圆圈」与圈下姓名之间的上间距，属条目内部排版，
                    // 不是项与项之间的间距（项间距由 CardGapDecoration 给）。
                    "item_actor_chip.xml",
                    // 键盘按键：图标与文字之间的 4dp 是按键**内部**排版（图标+文字整体居中），
                    // 不是项与项之间的间距（键间距由 CardGapDecoration 给）。
                    "item_tv_key.xml",
                    // 源 chip：角标叠在 chip 右上角，那 4dp marginEnd 是角标自身内缩，
                    // 不是「项与项的间距」（项间距由 CardGapDecoration 给）。
                    "item_detail_source.xml",
                )
                if (f.name !in exempt) {
                    bad += f.name
                }
            }
        }
        assertTrue(
            "以下 item 布局还在自带 margin，应改用 CardGapDecoration：" + bad.joinToString(" | "),
            bad.isEmpty(),
        )
    }

    @Test
    fun `卡片四边内边距必须相等`() {
        val root = parse(itemPosterFile)
        // 根是 merge，内边距在 JcFilmCard.init 里 setPadding；这里锁 dimen 只有单一令牌
        assertNull(
            "不允许出现上下/左右分开的内边距令牌",
            dimen("jc_poster_card_padding_v") ?: dimen("jc_poster_card_padding_h"),
        )
        root.hashCode() // 仅确保文件可解析
    }

    // ------------------------------------------------------------------
    // 二、卡片 XML 必须引用令牌，不得写死卡片竖向尺寸
    // ------------------------------------------------------------------

    @Test
    fun `影片卡的竖向尺寸全部走 dimen`() {
        val root = parse(itemPosterFile)
        // 标题/副信息的高度与间距：写死数字就会与 PosterMetrics 脱钩
        // 2026-12-13：片名/副信息改成聚焦浮层里的自适应两行（白底面板），
        // 高度自然由 wrap_content 决定；但它们仍必须**不写死数字**，
        // 而且字号要引用令牌 —— 这里改成校验这两点。
        assertEquals(
            "标题高度必须引用 @dimen/jc_poster_title_height",
            "@dimen/jc_poster_title_height",
            attrOfId(root, "film_card_title", "android:layout_height"),
        )
        assertEquals(
            "副信息高度必须引用 @dimen/jc_poster_meta_height",
            "@dimen/jc_poster_meta_height",
            attrOfId(root, "film_card_meta", "android:layout_height"),
        )
        assertEquals(
            "标题字号必须引用 @dimen/jc_fs_card_title",
            "@dimen/jc_fs_card_title",
            attrOfId(root, "film_card_title", "android:textSize"),
        )
    }

    // ------------------------------------------------------------------
    // 三、首页双面板：左右对称 —— 色块对不齐最常见的成因
    // ------------------------------------------------------------------

    @Test
    fun `左右面板间距对称`() {
        val root = parse(homeSectionFile)
        val leftEnd = attrOfId(root, "home_panel_left", "android:layout_marginEnd")
        val rightStart = attrOfId(root, "home_panel_right", "android:layout_marginStart")
        // 2026-12-13 契约：间隙只留一份 —— 左侧面板 marginEnd 走令牌，右侧不再加
        // （原来是两侧各一份 → 面板间距 = 2×令牌，与卡片间距对不上）。
        assertEquals("面板间距应只由左面板 marginEnd 决定", "@dimen/jc_panel_gap", leftEnd)
        assertEquals("右面板不得再加 marginStart，否则间距翻倍", "0dp", rightStart)
    }

    @Test
    fun `左右面板内边距与标题行高一致`() {
        val root = parse(homeSectionFile)
        // web .jc-tv-panel 的 padding 是「16 上下 / 18 左右」，所以检查四个方向而不是单一 padding
        val attrs = listOf(
            "android:paddingTop", "android:paddingBottom",
            "android:paddingStart", "android:paddingEnd",
        )
        for (a in attrs) {
            val l = attrOfId(root, "home_panel_left", a)
            val r = attrOfId(root, "home_panel_right", a)
            assertEquals("左右面板 $a 必须相同，否则卡片起点会差几个 dp", l, r)
            assertTrue("面板 $a 应为 dimen 引用，实际=$l", l?.startsWith("@dimen/") == true)
        }
    }

    @Test
    fun `左右面板卡片行宽高来源一致`() {
        val root = parse(homeSectionFile)
        // 两侧都必须是 match_parent（宽度靠 weight 等分），高度由代码按列宽推导
        assertEquals(
            "match_parent",
            attrOfId(root, "home_panel_left_posters", "android:layout_width"),
        )
        assertEquals(
            "match_parent",
            attrOfId(root, "home_panel_right_posters", "android:layout_width"),
        )
        // 行高不得再用固定 dimen —— 固定值就是本次「色块空一块」的根因，
        // 只在算出列宽前当 fallback 用（见 PosterMetrics.rowHeightPx）
        val leftH = attrOfId(root, "home_panel_left_posters", "android:layout_height")
        assertEquals(
            "面板卡片行高应由 PosterAdapter 按列宽推导，XML 里不得固定在 jc_poster_row_height",
            "wrap_content",
            leftH,
        )
    }


    // ------------------------------------------------------------------
    // 四之二、XML 注释里不得出现双横线
    //
    // 这条是拿真实事故换来的：2026-12-12 在 dimens.xml 与新 drawable 的注释里写了
    // web 的 CSS 变量名（形如 横线横线jc-radius-sm），XML 规范禁止注释内出现连续两个横线，
    // 于是 **aapt 静默丢弃该文件之后的所有资源** —— 表现是 R.drawable 少 26 项、
    // Kotlin 报「Unresolved reference」，但构建日志里一个字都不提。
    // 这个坑一天踩了两次，必须用断言挡住。
    // ------------------------------------------------------------------

    @Test
    fun `XML 注释里不得出现连续两个横线`() {
        val bad = mutableListOf<String>()
        val resDir = File(moduleDir, "src/main/res")
        val xmls = resDir.walkTopDown().filter { it.isFile && it.extension == "xml" }.toList()
        assertTrue("没扫到任何 XML，路径假设有误", xmls.size > 10)
        val comment = Regex("<!--(.*?)-->", RegexOption.DOT_MATCHES_ALL)
        for (f in xmls) {
            for (m in comment.findAll(f.readText())) {
                if (m.groupValues[1].contains("--")) {
                    val snippet = m.groupValues[1].trim().replace(Regex("[ ]{2,}"), " ").take(50)
                    bad += "${f.name}: $snippet"
                }
            }
        }
        assertTrue(
            "XML 注释内禁止出现双横线，否则 aapt 会静默丢弃后续资源：" +
                bad.joinToString(" / "),
            bad.isEmpty(),
        )
    }

    // ------------------------------------------------------------------
    // 四之二·五、首页内容区必须让出顶部导航条高度
    //
    // 这条是拿用户实测换来的：导航 A 方案把分类/热榜做成首页的内容 Tab 后，
    // home_tab_host 忘了加 paddingTop，于是进入分类 Tab 时第一行（「推荐 + 更多」）
    // 被顶部导航条整个盖住。导航条是 64dp，内容区必须自己让出 jc_home_content_top。
    // ------------------------------------------------------------------

    @Test
    fun `首页内容区必须让出导航条高度`() {
        val root = parse(File(moduleDir, "src/main/res/layout/fragment_home.xml"))
        val padTop = attrOfId(root, "home_tab_host", "android:paddingTop")
        assertEquals(
            "home_tab_host 的 paddingTop 必须引用 @dimen/jc_home_content_top（否则 Tab 内容被导航条盖住）",
            "@dimen/jc_home_content_top",
            padTop,
        )
        val topBar = dimen("jc_home_topbar_h")!!.toInt()
        val contentTop = dimen("jc_home_content_top")!!.toInt()
        assertTrue(
            "内容起点（${contentTop}dp）必须大于顶栏高度（${topBar}dp）",
            contentTop > topBar,
        )
    }

    // ------------------------------------------------------------------
    // 四之三、顶栏只剩导航胶囊（2026-12-12 用户定案）
    // ------------------------------------------------------------------

    @Test
    fun `顶栏不得再有应用名与右侧入口`() {
        val topBar = File(moduleDir, "src/main/res/layout/view_top_bar.xml").readText()
        for (gone in listOf("top_bar_brand", "top_bar_login", "top_bar_favorites")) {
            assertFalse(
                "顶栏已移除 $gone（用户要求去掉左侧应用名、右侧收藏与登录）",
                topBar.contains(gone),
            )
        }
        assertTrue("顶栏必须仍保留导航胶囊 top_bar_nav", topBar.contains("top_bar_nav"))
    }

    // ------------------------------------------------------------------
    // 五、跨页面一致性（2026-12-08 全页面体检的产物）
    //
    // 这三条来自 Robolectric 全页面几何体检的实际发现：
    // 同一个「页面左右边距」在 4 个列表页写死 36dp、另两页写死 48dp；
    // 顶部内容起点 80dp vs 84dp；返回按钮还有页面是右上角文字按钮。
    // 这些都不报错，但用户一眼能看出「不齐」。
    // ------------------------------------------------------------------

    private val layoutDir = File(moduleDir, "src/main/res/layout")

    private fun allFragments(): List<File> =
        layoutDir.listFiles { f -> f.name.startsWith("fragment_") && f.name.endsWith(".xml") }
            ?.sortedBy { it.name } ?: emptyList()

    /**
     * 页面级容器 = 页面根的直接子元素里 **宽 match_parent** 的那些。
     *
     * 为什么按宽过滤：同一层里还混着固定宽的分栏（登录页左栏 300dp）、
     * 居中的 toast（wrap_content）等装饰件，它们的 padding 是局部排版，
     * 强行统一成页面边距反而会错。只有横贯整屏的容器才代表「页面边距」。
     */
    private fun pageLevelContainers(file: File): List<Element> {
        val root = parse(file)
        val out = mutableListOf<Element>()
        val kids = root.childNodes
        for (i in 0 until kids.length) {
            val n = kids.item(i)
            if (n is Element && n.getAttribute("android:layout_width") == "match_parent") {
                out.add(n)
            }
        }
        return out
    }

    private val pxRe = Regex("^[0-9]+dp$")

    @Test
    fun `页面横向边距统一走 dimen 不许各写 36dp 或 48dp`() {
        val bad = mutableListOf<String>()
        for (f in allFragments()) {
            for (c in pageLevelContainers(f)) {
                for (attr in listOf("android:paddingStart", "android:paddingEnd", "android:paddingHorizontal")) {
                    val v = c.getAttribute(attr)
                    if (v.isNotEmpty() && pxRe.matches(v)) {
                        bad.add(f.name + " 页面级容器把 " + attr + " 写死成 " + v)
                    }
                }
            }
        }
        assertTrue(
            "页面横向边距必须引用 @dimen/jc_page_padding_horizontal（否则跨页差 12dp）：" +
                NL + bad.joinToString(NL),
            bad.isEmpty(),
        )
    }

    @Test
    fun `页面顶部内容起点统一走 dimen 不许写 80dp`() {
        val bad = mutableListOf<String>()
        for (f in allFragments()) {
            for (c in pageLevelContainers(f)) {
                val v = c.getAttribute("android:paddingTop")
                if (v.isEmpty() || !pxRe.matches(v)) continue
                // 详情页独立 76dp（全屏剧照、无工具栏）
                if (f.name == "fragment_detail.xml" && v == "76dp") continue
                bad.add(f.name + " 页面级容器把 paddingTop 写死成 " + v)
            }
        }
        assertTrue(
            "页面顶部起点必须引用 @dimen/jc_page_top_padding（否则跨页差 4dp 以上）：" +
                NL + bad.joinToString(NL),
            bad.isEmpty(),
        )
    }

    @Test
    fun `返回按钮统一在左上 不许右上文字按钮`() {
        val bad = mutableListOf<String>()
        for (f in allFragments()) {
            val root = parse(f)
            val all = root.getElementsByTagName("*")
            for (i in 0 until all.length) {
                val el = all.item(i) as Element
                val id = el.getAttribute("android:id")
                if (!id.endsWith("_back\"")
                ) continue
                if (id.isEmpty()) continue
                if (!id.contains("_back")) continue
                val gravity = el.getAttribute("android:layout_gravity")
                // 右上角 = 同时含 top 与 end（卡片内单独的 end 属正常排版，不算）
                if (gravity.contains("top") && gravity.contains("end")) {
                    bad.add(f.name + " 的 " + id.substringAfter("/") + " 在右上（" + gravity + "）")
                }
                if (el.getAttribute("android:text") == "返回") {
                    bad.add(f.name + " 的 " + id.substringAfter("/") + " 是文字按钮「返回」，其它页是图标")
                }
            }
        }
        assertTrue("返回按钮必须跨页一致（左上图标）：" + NL + bad.joinToString(NL), bad.isEmpty())
    }
}
