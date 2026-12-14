package com.jerocine.shell.focus

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 初始焦点竞态判定（2026-12-14）。
 *
 * 首页冷启动聚焦「随机」的根因是抢早了：头部 ViewHolder 没绑好、或嵌套的水平列表还没子项，
 * requestFocus 落空后系统自己乱挑（真机落点之一是顶栏的「电影片」）。
 */
class InitialFocusAttemptTest {

        @Test
    fun `条件具备且焦点为空时抢`() {
        assertEquals(
            InitialFocusAttempt.Decision.APPLY,
            InitialFocusAttempt.decide(round = 0, maxRounds = 10, hasHeader = true, hasTarget = true, region = InitialFocusAttempt.Region.NONE),
        )
    }

    @Test
    fun `焦点被系统乱分到顶栏时仍应纠正`() {
        // 顶栏胶囊是「系统乱挑」的典型落点，不是用户意图 → 继续抢
        assertEquals(
            InitialFocusAttempt.Decision.APPLY,
            InitialFocusAttempt.decide(1, 10, true, true, InitialFocusAttempt.Region.TOP_BAR),
        )
    }

    @Test
    fun `用户已经到内容区就不再抢`() {
        assertEquals(InitialFocusAttempt.Decision.GIVE_UP, InitialFocusAttempt.decide(0, 10, true, true, InitialFocusAttempt.Region.CONTENT))
    }

    @Test
    fun `焦点在其它控件上时不抢`() {
        assertEquals(InitialFocusAttempt.Decision.GIVE_UP, InitialFocusAttempt.decide(0, 10, true, true, InitialFocusAttempt.Region.OTHER))
    }

    @Test
    fun `头部还没绑好就等下一帧`() {
        assertEquals(InitialFocusAttempt.Decision.WAIT, InitialFocusAttempt.decide(0, 10, hasHeader = false, hasTarget = true, region = InitialFocusAttempt.Region.NONE))
    }

    @Test
    fun `头部绑好但内容还没子项也要等`() {
        // 嵌套的水平 RecyclerView 常常在父列表 layout 完的同一帧里还没有 card 子项
        assertEquals(InitialFocusAttempt.Decision.WAIT, InitialFocusAttempt.decide(2, 10, hasHeader = true, hasTarget = false, region = InitialFocusAttempt.Region.NONE))
    }

    @Test
    fun `轮次用尽必须收手`() {
        val last = 9
        assertEquals(InitialFocusAttempt.Decision.GIVE_UP, InitialFocusAttempt.decide(last, 10, hasHeader = false, hasTarget = true, region = InitialFocusAttempt.Region.NONE))
    }
}