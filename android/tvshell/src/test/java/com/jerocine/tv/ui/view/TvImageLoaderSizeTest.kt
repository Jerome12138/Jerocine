package com.jerocine.tv.ui.view

import org.junit.Assert.assertEquals
import org.junit.Test

/** 低配(LITE)分档(2026-12-25): 图片加载尺寸降一档。 */
class TvImageLoaderSizeTest {

    @Test
    fun `FULL 档保持原尺寸`() {
        assertEquals(360 to 480, posterSizeFor(false))
        assertEquals(960 to 540, backdropSizeFor(false))
    }

    @Test
    fun `LITE 档尺寸降一档`() {
        assertEquals(240 to 320, posterSizeFor(true))
        assertEquals(640 to 360, backdropSizeFor(true))
    }
}
