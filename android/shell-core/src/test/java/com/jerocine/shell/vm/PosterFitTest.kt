package com.jerocine.shell.vm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 海报位缩放判定（2026-12-13）。
 *
 * 用例里的数字取自线上真实封面：
 * - 270×405 / 270×400 / 270×360（多数影片，竖图）
 * - 270×216（《现在就出发第4季》《奔跑吧》这类综艺，横图）
 */
class PosterFitTest {

    @Test
    fun `竖图不算横图 —— 继续 centerCrop 填满海报位`() {
        assertFalse(PosterFit.isLandscape(270, 405))
        assertFalse(PosterFit.isLandscape(270, 400))
        assertFalse(PosterFit.isLandscape(270, 360))
    }

    @Test
    fun `横图要 fitCenter —— 否则 centerCrop 会把主体放大数倍`() {
        assertTrue(PosterFit.isLandscape(270, 216))
        assertTrue(PosterFit.isLandscape(1920, 1080))
    }

    @Test
    fun `正方形按竖图处理`() {
        // 宽 == 高不裁切也不放大，centerCrop 对正方形等价于 fitCenter，沿用默认即可
        assertFalse(PosterFit.isLandscape(300, 300))
    }

    @Test
    fun `尺寸未知时不改缩放 —— 免得占位阶段留突兀白边`() {
        assertFalse(PosterFit.isLandscape(0, 216))
        assertFalse(PosterFit.isLandscape(270, 0))
        assertFalse(PosterFit.isLandscape(0, 0))
        assertFalse(PosterFit.isLandscape(-270, 216))
    }
}