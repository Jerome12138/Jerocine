package com.jerocine.tv.ui.view

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import com.jerocine.tv.R

/**
 * 静态骨架屏占位（M6 Task 29）。
 *
 * 只做两种形态，不做通用万能组件：
 * - [Mode.ROWS]：首屏纵向列表行（海报行条带）
 * - [Mode.GRID]：卡片网格
 *
 * **尺寸全部取自资源**，且与真实内容共用同一批 `dimen`
 * （`jc_poster_row_height` / `jc_poster_card_width` / `jc_poster_cover_*`），
 * 所以骨架与内容是同高的——不会出现「加载完跳一下」。
 * 本期不做微光动画（两档都静态）。
 */
class SkeletonView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    enum class Mode {
        ROWS,
        GRID,

        /**
         * 详情页（2026-12-13 用户：详情页刚进入的占位不好看）。
         *
         * 形状与真实版式一一对应：左竖海报（200×267dp，3:4）+ 右信息列
         * （标题条 / chips 条 / 两行文字条）。之前的 ROWS 模式画的是「海报行条带」，
         * 跟详情页版式毫无关系，看起来就是一块随机灰条。
         */
        DETAIL,

        /**
         * 片库（分类库）页（2026-12-13 用户：加载态占位太难看，重新设计）。
         *
         * 之前这里用的是 [Mode.GRID]：一条整宽的海报网格，而片库真实版式是
         * **左右分栏**（左=筛选胶囊 2/5，右=海报网格 3/5）。整宽网格既不贴合版式，
         * 又和右侧海报区错位，所以看着「难看」。
         *
         * 现在按真实版式画：
         * - 左栏 32%：三组「标题短条 + 3×2 胶囊格」
         * - 右栏：2 行 × N 列海报（N 按右栏可用宽反算，与真实网格同一套算式）
         */
        CATALOG,
    }

    /**
     * ROWS 模式的行高覆盖（px）。-1 = 用 dimen 里的 `jc_poster_row_height`。
     *
     * 为什么要可覆盖：卡片宽度是「按列数反算」的，行高也跟着列宽走（见 PosterMetrics），
     * 固定 238dp 只在 130dp 卡宽下才对。首页面板 3 列后真实行高约 203dp，
     * 骨架若仍画 238dp，加载完就会缩一下。调用方算好传进来即可同高。
     */
    var rowHeightOverridePx: Int = -1
        set(value) {
            field = value
            if (mode == Mode.ROWS) setMode(Mode.ROWS)
        }

    /**
     * GRID 模式的列数。-1 = 用默认 4 列。
     * 必须与真实列表的 spanCount 一致，否则占位格与内容格错位（2026-12-12 item5）。
     */
    var gridColumns: Int = -1
        set(value) {
            field = value
            if (mode == Mode.GRID) setMode(Mode.GRID)
        }

    /**
     * GRID 模式的每列宽（px）。-1 = 用 dimen 的 `jc_poster_card_width`。
     *
     * 真实卡片宽是「(列表可用宽 − 列数×间距) / 列数」算出来的（PosterMetrics），
     * 占位格若用固定 130dp 就对不齐 —— 这正是用户看到的「灰色占位卡尺寸和位置不对」。
     */
    var gridCardWidthOverridePx: Int = -1
        set(value) {
            field = value
            if (mode == Mode.GRID) setMode(Mode.GRID)
        }

    private var mode: Mode? = null

    /**
     * 占位块颜色：白色 18% 不透明（`jc_text_secondary`=#B3FFFFFF 的同族更淡版本）。
     * 不取 `R.color` 是因为该色定义在 `player-core` 模块，tvshell 侧只按常量用。
     */
    private val placeholderColor: Int = Color.argb(46, 255, 255, 255)

    /** 上一帧用于计算的宽度；变了才重建，避免布局抖动 */
    private var laidOutWidth = -1

    init {
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            // GRID / CATALOG 的尺寸依赖实测宽，宽度变了要重建
            if ((mode == Mode.GRID || mode == Mode.CATALOG) && width > 0 && width != laidOutWidth) {
                laidOutWidth = width
                // 在布局过程中改子视图层级会被后续 measure 覆盖，且可能触发重复布局；
                // 投递一帧后再重建。
                post { mode?.let { setMode(it) } }
            }
        }
        orientation = VERTICAL
        isFocusable = false
        isClickable = false
        isFocusableInTouchMode = false
        visibility = GONE
    }

    fun setMode(mode: Mode) {
        this.mode = mode
        removeAllViews()
        when (mode) {
            Mode.ROWS -> {
                // 两行海报条带：行高与真实列表项同源（外部给了推导值就用它）
                val rowH = if (rowHeightOverridePx > 0) rowHeightOverridePx
                else dimenPx(R.dimen.jc_poster_row_height)
                repeat(2) {
                    addView(row(rowH))
                }
            }
            Mode.CATALOG -> {
                val totalW = if (width > 0) width else resources.displayMetrics.widthPixels
                val leftW = (totalW * CATALOG_LEFT_RATIO).toInt()
                val colGap = dimenPx(R.dimen.jc_space_2)
                val rightW = (totalW - leftW - colGap).coerceAtLeast(0)
                addView(LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                    addView(catalogFilters(leftW))
                    addView(catalogGrid(rightW).apply {
                        (layoutParams as LayoutParams).marginStart = colGap
                    })
                })
            }
            Mode.DETAIL -> {
                // 与 fragment_detail.xml 的 Hero 行同源：海报 200dp × 267dp，间距 jc_space_6
                val density = resources.displayMetrics.density
                val posterW = dimenPx(R.dimen.jc_detail_poster_w)
                val posterH = dimenPx(R.dimen.jc_detail_poster_h)
                val gap = dimenPx(R.dimen.jc_space_6)
                val lineGap = (8 * density).toInt()
                addView(LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                    addView(block(posterW, posterH))
                    addView(LinearLayout(context).apply {
                        orientation = VERTICAL
                        layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = gap
                        }
                        // 标题（fs_xl 高≈34dp）
                        addView(block(LayoutParams.MATCH_PARENT, (34 * density).toInt()))
                        // chips 行（高 jc_detail_tag_h）
                        addView(block((160 * density).toInt(), dimenPx(R.dimen.jc_detail_tag_h)).apply {
                            (layoutParams as LayoutParams).topMargin = lineGap
                        })
                        // 元信息两行
                        repeat(2) {
                            addView(block(LayoutParams.MATCH_PARENT, (18 * density).toInt()).apply {
                                (layoutParams as LayoutParams).topMargin = lineGap
                            })
                        }
                    })
                })
            }
            Mode.GRID -> {
                // 两行 × N 列：卡片宽高**与 JcFilmCard 完全同源**（同一套 PosterMetrics 算式）
                val perRow = if (gridColumns > 0) gridColumns else 4
                // 宽度优先用自身实测宽反算（骨架自己就是列表的内容区宽度，不必各页各算一遍）；
                // 首帧还没布局时退回 dimen，布局完成后 onLayout 会重算一次。
                val measured = width
                val cardW = when {
                    gridCardWidthOverridePx > 0 -> gridCardWidthOverridePx
                    measured > 0 -> com.jerocine.shell.vm.PosterMetrics.columnWidthPx(
                        measured, perRow, dimenPx(R.dimen.jc_poster_card_gap),
                    ).takeIf { it > 0 } ?: dimenPx(R.dimen.jc_poster_card_width)
                    else -> dimenPx(R.dimen.jc_poster_card_width)
                }
                val cardH = com.jerocine.shell.vm.PosterMetrics.cardHeightPx(cardW)
                    .takeIf { it > 0 } ?: dimenPx(R.dimen.jc_poster_cover_height)
                repeat(2) {
                    addView(gridRow(cardWidth = cardW, cardHeight = cardH, perRow = perRow))
                }
            }
        }
    }

    private fun row(heightPx: Int): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, heightPx)
        addView(block(LayoutParams.MATCH_PARENT, heightPx))
    }

    /**
     * 一行占位格。每个格子的内部结构与真实卡片一致：
     * 封面块（宽 = 列宽，高按 3:4 反算）+ 标题行 + 副信息行，
     * 整高 = PosterMetrics.cardHeightPx(列宽)，所以「加载完」不会跳，位置也对得上。
     */
    private fun gridRow(cardWidth: Int, cardHeight: Int, perRow: Int): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        val gap = dimenPx(R.dimen.jc_poster_card_gap)
        val padding = dimenPx(R.dimen.jc_poster_card_padding)
        val coverH = com.jerocine.shell.vm.PosterMetrics.coverHeightPx(cardWidth)
        repeat(perRow) {
            val cell = LinearLayout(context).apply {
                orientation = VERTICAL
                layoutParams = LayoutParams(cardWidth, cardHeight).also { it.marginEnd = gap }
                setPadding(padding, padding, padding, padding)
                addView(block(cardWidth - padding * 2, if (coverH > 0) coverH else cardHeight - padding * 2))
                addView(
                    block(cardWidth - padding * 2, dimenPx(R.dimen.jc_poster_title_height)).also { b ->
                        (b.layoutParams as LayoutParams).topMargin = dimenPx(R.dimen.jc_poster_title_gap)
                    },
                )
            }
            addView(cell)
        }
    }

    /**
     * 左栏骨架：三组「组标题 + 3 列胶囊」，尺寸与 item_category_filter_group.xml 对齐
     * （组上下内距 8dp、标题行高 13sp≈18dp、标题到胶囊 4dp、胶囊 32dp 高 + 间距 8dp）。
     */
    private fun catalogFilters(widthPx: Int): View = LinearLayout(context).apply {
        orientation = VERTICAL
        layoutParams = LayoutParams(widthPx, LayoutParams.WRAP_CONTENT)
        val groupPadV = dimenPx(R.dimen.jc_space_2)
        val titleH = (18 * resources.displayMetrics.density).toInt()
        val titleGap = dimenPx(R.dimen.jc_space_1)
        val chipH = dimenPx(R.dimen.jc_btn_h_sm)
        val chipGap = dimenPx(R.dimen.jc_space_2)
        // 与真实筛选列数同源（2026-12-14 由 3 改 4）：骨架必须和内容一样排布，
        // 否则加载完成那一下会跳（这正是当初「占位卡尺寸和位置不对」的同类问题）
        val perRow = 4
        val chipW = ((widthPx - chipGap * (perRow - 1)) / perRow).coerceAtLeast(0)
        repeat(3) {
            val group = LinearLayout(context).apply {
                orientation = VERTICAL
                layoutParams = LayoutParams(widthPx, LayoutParams.WRAP_CONTENT).also {
                    it.topMargin = groupPadV
                }
                addView(block((widthPx * 0.45f).toInt(), titleH, SkeletonTone.LINE))
            }
            repeat(2) { rowIndex ->
                val row = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    layoutParams = LayoutParams(widthPx, LayoutParams.WRAP_CONTENT).also {
                        it.topMargin = if (rowIndex == 0) titleGap else chipGap
                    }
                }
                repeat(perRow) { col ->
                    row.addView(block(chipW, chipH, SkeletonTone.PILL).apply {
                        (layoutParams as LayoutParams).marginEnd = if (col == perRow - 1) 0 else chipGap
                    })
                }
                group.addView(row)
            }
            addView(group)
        }
    }

    /** 右栏骨架：2 行 × N 列海报，列宽按右栏可用宽反算（与真实网格同一算式）。 */
    private fun catalogGrid(widthPx: Int): View = LinearLayout(context).apply {
        orientation = VERTICAL
        layoutParams = LayoutParams(widthPx, LayoutParams.WRAP_CONTENT)
        val gap = dimenPx(R.dimen.jc_poster_card_gap)
        val perRow = CATALOG_GRID_COLUMNS
        val cardW = com.jerocine.shell.vm.PosterMetrics.columnWidthPx(widthPx, perRow, gap)
            .takeIf { it > 0 } ?: dimenPx(R.dimen.jc_poster_card_width)
        val cardH = com.jerocine.shell.vm.PosterMetrics.cardHeightPx(cardW)
            .takeIf { it > 0 } ?: dimenPx(R.dimen.jc_poster_cover_height)
        repeat(2) { rowIndex ->
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                layoutParams = LayoutParams(widthPx, LayoutParams.WRAP_CONTENT).also {
                    it.topMargin = if (rowIndex == 0) 0 else gap
                }
            }
            repeat(perRow) { col ->
                row.addView(block(cardW, cardH).apply {
                    (layoutParams as LayoutParams).marginEnd = if (col == perRow - 1) 0 else gap
                })
            }
            addView(row)
        }
    }

    /**
     * 骨架块（2026-12-13 重新设计）。
     *
     * 用户反馈「片库加载态占位太难看」。原来所有块都是**同一个白色 18%、同一档 8dp 圆角**，
     * 于是整个加载态是一片发白的方块阵列，既没有材质区分，也比真实内容亮一截。
     * 现在按块的角色分三档（都取「白 10~13%」，比原来更暗，接近真实的暗色卡片）：
     * - [SkeletonTone.POSTER]：海报位 —— 8dp 圆角、白 12%
     * - [SkeletonTone.PILL]：chip / 胶囊 —— 半高圆角（真胶囊）、白 10%
     * - [SkeletonTone.LINE]：标题细条 —— 4dp 圆角、白 10%
     */
    private enum class SkeletonTone(val alpha: Int, val radiusRatio: Float, val radiusDp: Float) {
        POSTER(31, 0f, 8f),
        PILL(26, 0.5f, 0f),
        LINE(26, 0f, 4f),
    }

    private fun block(
        widthPx: Int,
        heightPx: Int,
        tone: SkeletonTone = SkeletonTone.POSTER,
    ): View = View(context).apply {
        layoutParams = LayoutParams(widthPx, heightPx)
        background = GradientDrawable().apply {
            cornerRadius = if (tone.radiusRatio > 0f) heightPx * tone.radiusRatio else dp(tone.radiusDp)
            setColor(android.graphics.Color.argb(tone.alpha, 255, 255, 255))
        }
    }

    private fun dimenPx(resId: Int): Int =
        resources.getDimensionPixelSize(resId)

    private companion object {
        /** 左栏（筛选）占内容宽的比例 —— 与 fragment_category_library 的 weight 2:4 一致 */
        const val CATALOG_LEFT_RATIO = 2f / 6f

        /** 片库右栏海报网格列数 */
        const val CATALOG_GRID_COLUMNS = 4
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
}
