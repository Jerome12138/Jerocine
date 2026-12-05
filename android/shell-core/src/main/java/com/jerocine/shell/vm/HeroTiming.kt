package com.jerocine.shell.vm

/**
 * hero 自动轮播的计时**决策层**（M6 Task 31 第二轮）。
 *
 * 计时器本身不可单测（要挂 Handler），所以把「下一次该在什么时候触发」
 * 和「现在该不该停」抽成纯函数，只让视图层负责 send/postDelayed。
 */
object HeroTiming {

    /** 规格 §5.10：6 秒切一张。 */
    const val INTERVAL_MS = 6000L

    /** 到点了没有（now 与 deadline 都是调用方的时钟毫秒） */
    fun isDue(nowMs: Long, deadlineMs: Long): Boolean = nowMs >= deadlineMs

    /**
     * 下一次触发时刻。
     *
     * @param fromMs 从哪一刻起算——**手动切换要传「手动那一刻」，不能传上一轮的 deadline**。
     *   否则手动切完时旧 deadline 可能只剩 1 秒，用户刚切过去就被自动翻走。
     */
    fun nextDeadline(fromMs: Long): Long = fromMs + INTERVAL_MS

    /**
     * 当前是否应该停表：少于 2 张不必转，页面不在前台（停止态）必须停。
     */
    fun shouldStop(itemCount: Int, inStoppedState: Boolean): Boolean =
        inStoppedState || itemCount <= 1
}
