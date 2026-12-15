package com.jerocine.shell.focus

/**
 * 首页滚动锚点的**跨实例**持有者（2026-12-13）。
 *
 * 修的问题：用户从详情页返回首页时，焦点总落在 hero 上、而不是离开时点的那个卡片。
 *
 * 根因不是恢复逻辑写错了，而是**持有者放错了位置**：
 * `FocusRestorer` 原先是 `HomeFragment` 的实例字段，而首页导航用的是
 * `replace(R.id.page_container, HomeFragment.newInstance())` —— fragment 被销毁，
 * 返回时是一个**全新实例**，`anchor` 自然是 null，于是走进「首次进入」分支：
 * 滚回顶部 + 焦点交给头部（hero / 金刚区）。表现就是「每次都回到 hero」。
 *
 * 所以锚点必须活在 fragment 生命周期之外。放在 object 里（进程级）：
 * - 进程内来回首页/二级页 → 锚点保留 → 恢复离开时的位置与焦点；
 * - 进程被杀后重开 → object 清空 → 正确当作首次进入（回顶部）。
 *
 * 只放「首页」这一份：其它页面没有「返回要保持滚动」的需求，
 * 给每页都建一个持有者反而会让状态更难推理。
 */
object HomeFocusRestorer {
    val restorer = FocusRestorer()

    /**
     * 首页列表「首个可见项位置 + 顶部偏移」——**也必须跨实例**。
     *
     * 2026-12-13 第二次修：只把 `FocusRestorer` 提到 object 是不够的。
     * 首页恢复分支判据是 `scrollAnchorPos >= 0`，而 scrollAnchorPos 当时仍是
     * HomeFragment 的实例字段（初值 -1）；新实例恒为 -1 → 每次都走「首次进入」分支
     * → 滚回顶部 + 焦点交还 hero。用户看到的「返回还是聚焦 hero」就是这个。
     */
    var scrollPos: Int = -1
    var scrollOffset: Int = 0

    /**
     * 清空全部首页锚点（2026-12-14）。
     *
     * 时机：`NativeShellActivity.onCreate` 且 `savedInstanceState == null` —— 即「用户新开一次
     * 应用」，而不是「从后台切回来」或「从二级页返回」。
     *
     * 为什么必须清：这是个**进程级** object，进程不退出就一直活着。用户从桌面重新打开时
     * 进程往往还在，于是锚点还在 → 首页直接恢复到「上次关闭前的焦点」，
     * 而用户期望的是「重新打开从开头开始」（用户明确要求）。
     * 从二级页返回时不会走 onCreate，所以那条路径的「回到离开位置」不受影响。
     */
    fun reset() {
        restorer.clear()
        scrollPos = -1
        scrollOffset = 0
    }
}
/**
 * 列表页「首次进入时把焦点交给内容」的判定（2026-12-13 用户要求）。
 *
 * 现象：演员/热榜/分类/收藏/历史这些页面刚进入时，焦点停在**返回按钮**上 ——
 * 因为返回按钮是布局里第一个可聚焦 View，Android 的默认焦点算法就选它。
 * 用户每次进来都要多按一次 Down 才到内容，很别扭。
 *
 * 期望（用户明确）：
 * - 进入时直接聚焦内容元素；
 * - **不是让返回按钮不可聚焦** —— 继续向上仍然要能回到返回按钮。
 *
 * 所以只做「首次有数据时主动 requestFocus 一次」，返回按钮保留 focusable。
 * 用 [Claim] 保证只抢一次：用户在列表里移动过之后，再次提交数据（翻页/刷新）
 * 不能再把焦点拽回第一项。
 */
object InitialContentFocus {

    /** 每页一个实例，随 Fragment 生命周期重建（重建后重新抢一次是正确的） */
    class Claim {
        private var claimed = false

        /**
         * 首次满足条件时返回 true（调用方据此 requestFocus）。
         * @param hasContent 列表已有内容（空态不抢焦点，否则会聚焦到空列表上）
         */
        fun claim(hasContent: Boolean): Boolean {
            if (claimed || !hasContent) return false
            claimed = true
            return true
        }
    }
}
