package com.jerocine.player;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;

import org.junit.Test;

/** LiveColumns 滑动窗口单测：始终显示 3 列，边界处窗口平移补满。 */
public class LiveColumnsTest {

    @Test public void window_src() {
        // 源在左缘：窗口右移补满 3 列
        assertEquals(Arrays.asList(LiveKeyRouter.Column.SRC,
                LiveKeyRouter.Column.GROUP, LiveKeyRouter.Column.CHANNELS),
                LiveColumns.visible(LiveKeyRouter.Column.SRC));
    }

    @Test public void window_group() {
        assertEquals(Arrays.asList(LiveKeyRouter.Column.SRC,
                LiveKeyRouter.Column.GROUP, LiveKeyRouter.Column.CHANNELS),
                LiveColumns.visible(LiveKeyRouter.Column.GROUP));
    }

    @Test public void window_channels() {
        assertEquals(Arrays.asList(LiveKeyRouter.Column.GROUP,
                LiveKeyRouter.Column.CHANNELS, LiveKeyRouter.Column.GUIDE),
                LiveColumns.visible(LiveKeyRouter.Column.CHANNELS));
    }

    @Test public void window_guide() {
        // 指南在右缘：窗口左移补满 3 列
        assertEquals(Arrays.asList(LiveKeyRouter.Column.GROUP,
                LiveKeyRouter.Column.CHANNELS, LiveKeyRouter.Column.GUIDE),
                LiveColumns.visible(LiveKeyRouter.Column.GUIDE));
    }

    @Test public void window_alwaysThree() {
        for (LiveKeyRouter.Column c : LiveKeyRouter.Column.values()) {
            assertEquals("窗口恒为 3 列: " + c, 3, LiveColumns.visible(c).size());
        }
    }
}
