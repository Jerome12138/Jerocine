package com.jerocine.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;

import org.junit.Test;

/**
 * 直播「重试也不会成功」的错误必须不重试（2026-12-15）。
 *
 * 真机实测：咪咕对本站客户端版本返回 401 BLACK_APP_OR_TERMINAL 后，
 * 默认策略会退避重试，**从进入到报错白等 18 秒**，期间一直转圈。
 *
 * 这里锁的是分类口径本身：终态拒绝 → 不重试；暂时性/可自愈 → 保留重试。
 * 以后新增失败原因时，这条会提醒「分类完记得同时处理重试策略」。
 */
public class LiveLoadErrorPolicyTest {

    private static IOException wrap(MiguResolver.FailureKind kind) {
        return new IOException("outer",
                new MiguResolver.ResolveException(kind, "test"));
    }

    @Test
    public void 版权受限不重试() {
        assertTrue(LiveLoadErrorPolicy.isTerminal(wrap(MiguResolver.FailureKind.RESTRICTED)));
    }

    @Test
    public void 客户端被拉黑不重试() {
        assertTrue(LiveLoadErrorPolicy.isTerminal(wrap(MiguResolver.FailureKind.UPGRADE_REQUIRED)));
    }

    @Test
    public void 网络与签名类保留重试() {
        // 这两个是"值得再试一次"的：网络抖动、地址过期后重签
        assertFalse(LiveLoadErrorPolicy.isTerminal(wrap(MiguResolver.FailureKind.NETWORK)));
        assertFalse(LiveLoadErrorPolicy.isTerminal(wrap(MiguResolver.FailureKind.SIGN_INVALID)));
    }

    @Test
    public void 普通IO错误保留默认重试() {
        assertFalse(LiveLoadErrorPolicy.isTerminal(new IOException("plain")));
    }

    @Test
    public void 深层嵌套也能识别() {
        IOException deep = new IOException("a",
                new IOException("b", new MiguResolver.ResolveException(
                        MiguResolver.FailureKind.UPGRADE_REQUIRED, "deep")));
        assertTrue("异常链任意一层是终态拒绝即判定终态", LiveLoadErrorPolicy.isTerminal(deep));
    }
}
