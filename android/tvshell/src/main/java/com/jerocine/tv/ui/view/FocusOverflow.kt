package com.jerocine.tv.ui.view

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.jerocine.tv.R

/**
 * 让聚焦卡片的放大溢出**不被裁掉、也不越界盖住兄弟节点**（2026-12-14 重构）。
 *
 * 这一段前后改过三版，把每一版的教训写下来，免得第四次踩同一个坑：
 *
 * ① 最初只在**卡片自己**身上带 `marginEnd + bottomMargin` —— 让卡片「让出」放大空间。
 *    问题：每张卡（含最后一张）都带 margin，右侧/下侧被顶成两倍，四边不对称。
 *
 * ② 改成把**父链每一层 `clipChildren` 都设为 false** —— 卡片确实不被裁了，
 *    但列表会把内容画到**兄弟节点之上**：演员页「返回按钮 + 标题」排在列表之前绘制，
 *    一放开就被列表盖住（用户下滑时撞见）。
 *
 * ③ 只放开列表自身 → 边界又回到被裁（用户又看到「放大边缘被遮挡」）。
 *
 * 现在的口径（④）：分清 `clipChildren` 与 `clipToPadding` 的语义 ——
 * - `clipToPadding = true`（ViewGroup 默认）：子级被裁到**padding 盒**；
 * - `clipChildren = true`：子级被裁到**自身 bounds**。
 * 放大的溢出量（1.05 ⇒ 单边 2.5%，110dp 卡约 3dp、180dp 高卡约 5dp）本来就应该
 * 落在**父容器的 padding 里**（各页面横向留白 12~24dp），所以正确做法是：
 *
 * - 列表自身：`clipChildren=false` + `clipToPadding=false`（溢出可越过自己边界）；
 * - **祖先容器：只把 `clipToPadding` 设为 false**，`clipChildren` 保持原值 ——
 *   这样溢出能进入祖先的 padding 区，但**永远出不了祖先的 bounds**，
 *   盖不到 padding 之外的兄弟节点（标题栏、工具栏）。
 * - 列表自身再保证竖向留白 ≥ [jc_focus_overflow_pad]，让首/末行的上下溢出有地方落。
 *
 * 为什么竖向 padding 要在这里补、横向不补：竖向 padding 不改变卡片横向对齐；
 * 横向若自己加 padding 会让卡片相对页面标题**内缩**，视觉上对不齐，横向留白交给页面。
 */
object FocusOverflow {

    /** 向上最多走几层（防御性上限） */
    private const val MAX_DEPTH = 32

    /**
     * 列表**项的行级**放开裁切（2026-12-15）。
     *
     * 场景：一行里只有一个可聚焦按钮（分类页/热榜页的「更多」、演员页筛选头、详情页操作条）。
     * 按钮聚焦时放大 1.05 + 2dp 描边，超出的是**自己这一行的边界**，
     * 而列表项的 `clipChildren` 默认 true —— 放大的边被行边界切掉，
     * 用户看到的就是「聚焦白边被裁剪一部分」（分类页「更多」实测如此）。
     *
     * 与 [allowOverflow] 的分工：
     * - [allowOverflow] 管**列表本身**（卡片网格的溢出落点、绘制顺序）；
     * - 本方法管**行布局**，只放开裁切，不动 padding（动 padding 会让按钮位置漂移）。
     * 溢出的量由行自身的 padding 兜住（各行的 padding ≥ 8dp，1.05 放大只需 ~2dp）。
     */
    fun allowOverflowRow(row: View) {
        if (row !is ViewGroup) return
        row.clipChildren = false
        row.clipToPadding = false
    }

    fun allowOverflow(list: RecyclerView) {
        list.clipChildren = false
        list.clipToPadding = false

        // 竖向留白：首行向上、末行向下各溢出约 5dp，给 8dp 足够
        val pad = list.resources.getDimensionPixelSize(R.dimen.jc_focus_overflow_pad)
        if (list.paddingTop < pad) list.setPadding(list.paddingLeft, pad, list.paddingRight, list.paddingBottom)
        if (list.paddingBottom < pad) list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, pad)

        // 聚焦项**最后绘制**：RecyclerView 默认按 child 索引顺序画，
        // 放大后的卡片会被后面的邻居压在下面 —— 看起来就是「卡片被遮挡」。
        // 放到这里而不是各 Adapter 里，是因为首页近期历史 / 历史页 / 分类页各自有自己的
        // Adapter，逐个加必然漏（2026-12-14 用户报「首页卡片内影片卡被遮挡」就是漏了它们）。
        list.setChildDrawingOrderCallback { childCount, i ->
            val focused = (0 until childCount).firstOrNull {
                list.getChildAt(it)?.hasFocus() == true
            }
            when {
                focused == null -> i
                i == childCount - 1 -> focused
                i >= focused -> i + 1
                else -> i
            }
        }

        // 祖先：只放开 padding 裁切，不动 clipChildren（否则会盖住兄弟节点）
        var parent: android.view.ViewParent? = list.parent
        var depth = 0
        while (parent is ViewGroup && depth < MAX_DEPTH) {
            parent.clipToPadding = false
            parent = parent.parent
            depth++
        }
    }
}