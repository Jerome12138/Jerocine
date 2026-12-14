package com.jerocine.shell.focus

/**
 * 「初始焦点该不该现在抢」的判定（2026-12-14）。
 *
 * 为什么需要单独判定：首页冷启动聚焦一直是「随机」的 —— 因为它在**竞态**里抢焦点：
 * 1. 数据可能来两次（落盘快照 + 网络），第二次 `submitList` 会重建头部 ViewHolder；
 * 2. `scrollToPositionWithOffset(0, 0)` 是异步的，下一帧才真正生效；
 * 3. 嵌套的水平 RecyclerView（近期历史）在父列表 layout 完的同一帧里常常还没有子项；
 * 4. 抢不到时系统会**自己随便挑一个**可聚焦元素（真机挑到过顶栏的「电影片」）。
 *
 * 所以正确的做法不是「多试一次」，而是：**每轮先看条件是否真的具备，不具备就等下一帧**，
 * 并且一旦用户已经把焦点移到内容区就立刻收手，别跟他抢。
 *
 * 纯逻辑放在这里是为了可测：真机上一次冷启动只能观察一个结果，边界条件测不出来。
 */
object InitialFocusAttempt {

    /** 焦点当前落在哪个区域（由视图层判断后传入） */
    enum class Region {
        /** 屏幕上还没有焦点（冷启动最常见） */
        NONE,
        /** 顶栏导航胶囊：系统乱分配时的典型落点，**仍应纠正** */
        TOP_BAR,
        /** 内容区（卡片/hero/金刚区）：用户已到达目标区域，**不再动** */
        CONTENT,
        /** 其它（工具栏按钮、抽屉等） */
        OTHER,
    }

    enum class Decision { WAIT, APPLY, GIVE_UP }

    /**
     * @param round 当前是第几轮（0 起）
     * @param maxRounds 最多试几轮
     * @param hasHeader 头部 ViewHolder 是否已绑定（ConcatAdapter 的第 0 项）
     * @param hasTarget 头部里是否已经有**可聚焦内容**（近期历史卡片 / hero / 金刚区）
     * @param region 焦点当前所在区域
     */
    fun decide(
        round: Int,
        maxRounds: Int,
        hasHeader: Boolean,
        hasTarget: Boolean,
        region: Region,
    ): Decision {
        // 用户已经在内容区 / 其它控件上 → 收手（不再把焦点拽走）
        if (region == Region.CONTENT || region == Region.OTHER) return Decision.GIVE_UP
        // 条件齐了就抢：此时抢一定成功，不会把焦点交给系统乱挑
        if (hasHeader && hasTarget) return Decision.APPLY
        // 还没就绪：还有轮次就等下一帧，否则放弃（总比反复抢要好）
        return if (round + 1 >= maxRounds) Decision.GIVE_UP else Decision.WAIT
    }
}