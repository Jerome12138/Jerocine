package com.jerocine.shell.vm

/**
 * hero 轮播的索引推进（M6 Task 31）。纯逻辑，不依赖 Android 与计时器。
 *
 * 返回值约定（重要）：**合法索引或 null**。
 * 任何情况下都不返回 -1/-2 之类的哨兵值——哨兵会在某个调用点被当成索引用，
 * 而那时的崩溃栈离根因很远（真机上只会看到「轮播偶尔崩」）。
 */
object HeroCarousel {

    /**
     * 推进到下一张。
     *
     * @param current 当前索引，可为 null（尚未显示）
     * @param itemCount 当前图片数
     * @return 下一张的合法索引；**少于 2 张时返回 null**（不推进，避免「每 5 秒闪一次」）
     */
    fun next(current: Int?, itemCount: Int): Int? {
        if (itemCount <= 1) return null
        val cur = current ?: return 0
        // 越界的旧索引按环绕处理，避免数组下标崩溃
        val normalized = ((cur % itemCount) + itemCount) % itemCount
        return (normalized + 1) % itemCount
    }

    /**
     * 退到上一张（2026-12-13 用户要求「触摸/左键能左右切换」）。
     *
     * @return 上一张的合法索引；**返回 null 表示「不能再往前」**——
     *   可能是不足 2 张，也可能已经在第一张。两种情况的调用方处理一致：
     *   不切换，把焦点交给左边的历史区域（用户原话「左边到头时光标应该切换到左边的历史区域」）。
     *   这里仍然不返回 -1 之类的哨兵值（见文件头约定）。
     */
    fun prev(current: Int?, itemCount: Int): Int? {
        if (itemCount <= 1) return null
        val cur = current ?: return null
        val normalized = ((cur % itemCount) + itemCount) % itemCount
        return if (normalized == 0) null else normalized - 1
    }

    /**
     * 数据换新（banners 拉回、首页数据刷新）后应当停在哪张。
     *
     * 一律归零：旧索引 7 对上新列表 3 项会越界；而 clamp 到 2 会显示「错的第 3 张」，
     * 比回到第一张更难解释。
     *
     * @return 0 或 null（空列表时调用方不显示 hero）
     */
    fun afterDataChanged(itemCount: Int): Int? = if (itemCount <= 0) null else 0
}
