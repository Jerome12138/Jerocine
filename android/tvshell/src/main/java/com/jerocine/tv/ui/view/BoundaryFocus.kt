package com.jerocine.tv.ui.view

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView

/**
 * 统一的「焦点跨容器交接」（2026-12-15，第三版）。
 *
 * ## 为什么要重写
 *
 * 前两版都是**逐处开关**：`blockColumnEnd` / `blockRowEndDown` / `blockEndRight` /
 * `blockEndDown` / `boundaryUpTarget` / `boundaryEndTarget` / `boundaryStartTarget`。
 * 每修一条用户反馈就得新加一个开关，而开关是"拦不拦"的二元选择 ——
 * 于是同一个容器里"该拦的方向"和"该放的方向"必然打架：
 *
 * - 片库左栏筛选组：按组拦了下行 ⇒ 组与组之间跳不过去，只能在一个组里打转；
 * - 右栏结果网格：列 0 按 ← 被当成"行首"拦下 ⇒ 回不到左栏；
 * - 首页近期历史：行末按 → 被拦下 ⇒ 进不了右侧 Hero。
 *
 * ## 现在的规则（只有一条）
 *
 * > **到头 ≠ 停住。到头 = 换一组。**
 *
 * 1. 本列表在按键方向上**还有同一行/下一行** → 交回框架（它移动得是对的）；
 * 2. 没有（到头）→ 在**本列表之外**按几何最近找一个可聚焦视图：
 *    找到就交出去（跨到相邻容器），实在没有才停在原地。
 *
 * 关键点是第 2 步的"**本列表之外**"：`FocusFinder` 的几何最近搜索在"行末 →"时
 * 会算到下一行的第一张卡（因为那是最近的），这正是 2026-12-14 用户报的
 * 「滑到没有元素的时候会自动跳到更长的另外一行」。把同列表的候选整体排除，
 * 剩下的就只有"别的外层组" —— 也就是用户说的「到头后检查是否有别的外层组」。
 */
internal object BoundaryFocus {

    /** 判「在按键方向上」的容差（像素）：相邻容器常因取整差 1px */
    private const val EDGE_TOLERANCE = 1

    /**
     * 在 [from] 所在列表**之外**、[direction] 方向上找最近的可聚焦视图。
     *
     * @return 找到的视图；页面这个方向上真的没有别的东西时返回 null（调用方据此停住）
     */
    fun outside(from: View, direction: Int): View? {
        if (direction != View.FOCUS_LEFT && direction != View.FOCUS_RIGHT &&
            direction != View.FOCUS_UP && direction != View.FOCUS_DOWN
        ) {
            return null
        }
        val container = enclosingList(from) ?: return null
        val root = from.rootView as? ViewGroup ?: return null
        val origin = rectOf(from)
        if (origin.width() <= 0 || origin.height() <= 0) return null

        val candidates = ArrayList<View>(96)
        root.addFocusables(candidates, direction, ViewGroup.FOCUSABLES_ALL)

        var aligned: View? = null
        var alignedDelta = Int.MAX_VALUE
        var loose: View? = null
        var looseDelta = Int.MAX_VALUE

        for (v in candidates) {
            if (v === from) continue
            // 不用 isShown：它要求视图已挂到窗口上（Robolectric 里恒为 false，也就没法测）。
            // 这里只看整条祖先链的 visibility —— 被隐藏的浮层/抽屉里的按钮不能被选中。
            if (!v.isFocusable || !visibleChain(v, root)) continue
            // 本列表内的一律不算 —— 那正是要避免的「跳到同列表的别的行」
            if (isInside(container, v)) continue
            val r = rectOf(v)
            if (r.width() <= 0 || r.height() <= 0) continue

            val delta = when (direction) {
                View.FOCUS_RIGHT -> r.left - origin.right
                View.FOCUS_LEFT -> origin.left - r.right
                View.FOCUS_DOWN -> r.top - origin.bottom
                else -> origin.top - r.bottom
            }
            if (delta < -EDGE_TOLERANCE) continue

            val overlap = if (direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT) {
                overlapLength(origin.top, origin.bottom, r.top, r.bottom)
            } else {
                overlapLength(origin.left, origin.right, r.left, r.right)
            }
            // 有正交重叠的候选优先（同一视觉行/列上的兄弟容器），其次才看纯距离
            if (overlap > 0) {
                if (delta < alignedDelta) {
                    aligned = v
                    alignedDelta = delta
                }
            } else if (delta < looseDelta) {
                loose = v
                looseDelta = delta
            }
        }
        return aligned ?: loose
    }

    /** 从 [v] 一路到 [root]，每一层都是 VISIBLE 才算「看得见、可以接手焦点」 */
    private fun visibleChain(v: View, root: View): Boolean {
        var p: View? = v
        while (p != null) {
            if (p.visibility != View.VISIBLE) return false
            if (p === root) return true
            p = p.parent as? View
        }
        return true
    }

    /** [v] 是否在 [container] 的子树内 */
    private fun isInside(container: View, v: View): Boolean {
        var p: View? = v
        while (p != null) {
            if (p === container) return true
            p = p.parent as? View
        }
        return false
    }

    /** [from] 所在的最近一层 RecyclerView（跨容器时用它界定"本列表"） */
    private fun enclosingList(from: View): RecyclerView? {
        var p: View? = from
        while (p != null) {
            if (p is RecyclerView) return p
            p = p.parent as? View
        }
        return null
    }

    /**
     * 视图在**根视图坐标系**里的矩形。
     *
     * 不用 `getLocationOnScreen`：它依赖 AttachInfo，未挂载的视图恒返回 0,0
     * （Robolectric 里也就没法测）。这里沿父链累加 left/top —— 候选与本视图同在一个根里，
     * 同一个坐标系就够比较，也不需要窗口位置。
     */
    private fun rectOf(v: View): Rect {
        var x = 0
        var y = 0
        var p: View? = v
        while (p != null) {
            x += p.left
            y += p.top
            p = p.parent as? View
        }
        return Rect(x, y, x + v.width, y + v.height)
    }

    private fun overlapLength(a1: Int, a2: Int, b1: Int, b2: Int): Int {
        val lo = if (a1 > b1) a1 else b1
        val hi = if (a2 < b2) a2 else b2
        return if (hi > lo) hi - lo else 0
    }
}