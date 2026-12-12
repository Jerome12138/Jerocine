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

    enum class Mode { ROWS, GRID }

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

    private var mode: Mode? = null

    /**
     * 占位块颜色：白色 18% 不透明（`jc_text_secondary`=#B3FFFFFF 的同族更淡版本）。
     * 不取 `R.color` 是因为该色定义在 `player-core` 模块，tvshell 侧只按常量用。
     */
    private val placeholderColor: Int = Color.argb(46, 255, 255, 255)

    init {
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
            Mode.GRID -> {
                // 两行 × 四列：卡片宽高与 item_poster 同源
                repeat(2) {
                    addView(
                        gridRow(
                            cardWidth = dimenPx(R.dimen.jc_poster_card_width),
                            cardHeight = dimenPx(R.dimen.jc_poster_cover_height),
                            perRow = 4,
                        ),
                    )
                }
            }
        }
    }

    private fun row(heightPx: Int): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, heightPx)
        addView(block(LayoutParams.MATCH_PARENT, heightPx))
    }

    private fun gridRow(cardWidth: Int, cardHeight: Int, perRow: Int): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        repeat(perRow) {
            addView(block(cardWidth, cardHeight).also { b ->
                (b.layoutParams as LayoutParams).marginEnd = dimenPx(R.dimen.jc_caption_size)
            })
        }
    }

    private fun block(widthPx: Int, heightPx: Int): View = View(context).apply {
        layoutParams = LayoutParams(widthPx, heightPx)
        background = GradientDrawable().apply {
            cornerRadius = dp(8f)
            setColor(placeholderColor)
        }
    }

    private fun dimenPx(resId: Int): Int =
        resources.getDimensionPixelSize(resId)

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
}
