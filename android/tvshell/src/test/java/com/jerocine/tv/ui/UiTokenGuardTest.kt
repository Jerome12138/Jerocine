package com.jerocine.tv.ui

import com.jerocine.shell.vm.PosterMetrics
import org.junit.Assert.assertEquals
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

    /** Gradle 单测的工作目录是模块根（tvshell/） */
    private val moduleDir = File(".").absoluteFile
    private val dimensFile = File(moduleDir, "src/main/res/values/dimens.xml")
    private val itemPosterFile = File(moduleDir, "src/main/res/layout/item_poster.xml")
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
    fun `卡片竖向尺寸与 PosterMetrics 常量同源`() {
        assertEquals("jc_poster_title_gap", PosterMetrics.TITLE_GAP_DP, dimen("jc_poster_title_gap"))
        assertEquals("jc_poster_title_height", PosterMetrics.TITLE_HEIGHT_DP, dimen("jc_poster_title_height"))
        assertEquals("jc_poster_meta_height", PosterMetrics.META_HEIGHT_DP, dimen("jc_poster_meta_height"))
        assertEquals(
            "jc_poster_card_margin_bottom",
            PosterMetrics.CARD_MARGIN_BOTTOM_DP,
            dimen("jc_poster_card_margin_bottom"),
        )
    }

    @Test
    fun `封面比例与 dimen 宽高同源`() {
        val w = dimen("jc_poster_cover_width")!!.toDouble()
        val h = dimen("jc_poster_cover_height")!!.toDouble()
        assertEquals("封面应为 122:163", 163.0 / 122.0, w.let { h / it }, 1e-9)
        assertEquals("PosterMetrics.COVER_RATIO 必须与 dimen 一致", h / w, PosterMetrics.COVER_RATIO, 1e-9)
    }

    @Test
    fun `卡片真实结构之和等于 cardHeightPx`() {
        // item_poster 的实际竖向堆叠：padding×2 + 封面 + 标题间距 + 标题 + 副信息 + 底边距
        val padding = 4 // android:padding 固定 4dp
        val colWidth = 116
        val cover = PosterMetrics.coverHeightPx(colWidth)
        val manual = padding * 2 + cover + PosterMetrics.TITLE_GAP_DP +
            PosterMetrics.TITLE_HEIGHT_DP + PosterMetrics.META_HEIGHT_DP + PosterMetrics.CARD_MARGIN_BOTTOM_DP
        assertEquals("cardHeightPx 必须等于逐项相加", manual, PosterMetrics.cardHeightPx(colWidth))
    }

    // ------------------------------------------------------------------
    // 二、卡片 XML 必须引用令牌，不得写死卡片竖向尺寸
    // ------------------------------------------------------------------

    @Test
    fun `item_poster 的竖向尺寸全部走 dimen`() {
        val root = parse(itemPosterFile)
        // 标题/副信息的高度与间距：写死数字就会与 PosterMetrics 脱钩
        assertEquals(
            "标题高度必须引用 @dimen/jc_poster_title_height",
            "@dimen/jc_poster_title_height",
            attrOfId(root, "poster_title", "android:layout_height"),
        )
        assertEquals(
            "副信息高度必须引用 @dimen/jc_poster_meta_height",
            "@dimen/jc_poster_meta_height",
            attrOfId(root, "poster_meta", "android:layout_height"),
        )
        assertEquals(
            "标题上间距必须引用 @dimen/jc_poster_title_gap",
            "@dimen/jc_poster_title_gap",
            attrOfId(root, "poster_title", "android:layout_marginTop"),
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
        assertEquals("左面板 marginEnd 与右面板 marginStart 必须同源同值", leftEnd, rightStart)
        assertTrue("面板间距不得写死，应走 dimen", leftEnd?.startsWith("@dimen/") == true)
    }

    @Test
    fun `左右面板内边距与标题行高一致`() {
        val root = parse(homeSectionFile)
        val leftPad = attrOfId(root, "home_panel_left", "android:padding")
        val rightPad = attrOfId(root, "home_panel_right", "android:padding")
        assertEquals("左右面板 padding 必须相同，否则卡片起点会差几个 dp", leftPad, rightPad)
        assertTrue("面板 padding 应为 dimen 引用", leftPad?.startsWith("@dimen/") == true)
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
    // 四、行高推导本身的关键性质
    // ------------------------------------------------------------------

    @Test
    fun `行高等于卡片高加顶部留白 不留缝`() {
        val col = 116
        val top = 6
        val fallback = 238
        val row = PosterMetrics.rowHeightPx(col, top, fallback)
        assertEquals(PosterMetrics.cardHeightPx(col) + top, row)
        assertTrue("推导行高必须小于固定 238dp，否则说明没生效", row < fallback)
    }
}