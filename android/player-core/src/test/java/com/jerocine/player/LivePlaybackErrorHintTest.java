package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 直播失败话术：把 2004 这类粗粒度错误码翻译成用户能懂、且能照做的一句话。
 *
 * <p>真实触发场景（2026-12-04 线上抽样 143 个频道）：移动 IPv6 OTT 源对非移动网络回 403、
 * 内蒙古 nmtv 的腾讯云 txSecret 失效回 403 —— 都表现为「播放出错 2004」。
 */
public class LivePlaybackErrorHintTest {

    @Test
    public void httpStatusWins_userCanAct() {
        // 403：防盗链/签名过期/运营商校验，换源是唯一出路
        String h = LivePlaybackErrorHint.hintFor(2004, 403);
        assertTrue(h.contains("403"));
        assertTrue(h.contains("换个频道"));

        assertTrue(LivePlaybackErrorHint.hintFor(2004, 401).contains("401"));

        // 404：源站删了旧路径，重试没用
        assertTrue(LivePlaybackErrorHint.hintFor(2004, 404).contains("失效"));

        // 429：限流与「源坏了」处置不同，必须能区分
        assertTrue(LivePlaybackErrorHint.hintFor(2004, 429).contains("限流"));
        assertTrue(LivePlaybackErrorHint.hintFor(2004, 503).contains("503"));
    }

    @Test
    public void noStatus_fallsBackToErrorCode() {
        // 2004 但没有具体状态码（连接被重置等）：仍要说人话，不能只说「播放出错 2004」
        String h = LivePlaybackErrorHint.hintFor(2004, 0);
        assertEquals("该频道暂时播不了 · 换个频道或切换播放源再试", h);

        // 2001/2002 是网络层：先让用户查网络，别急着换源
        assertTrue(LivePlaybackErrorHint.hintFor(2001, 0).contains("网络"));
        assertTrue(LivePlaybackErrorHint.hintFor(2002, 0).contains("网络"));

        // 2003：内容类型不对（常见于把 FLV 当 HLS）
        assertTrue(LivePlaybackErrorHint.hintFor(2003, 0).contains("画面"));
    }

    @Test
    public void unknown_returnsNull_soCallerKeepsDiagnostics() {
        // 不认识的码不要硬编一句「播放出错」，保留原始诊断（含错误码/地址）供排障
        assertNull(LivePlaybackErrorHint.hintFor(1001, 0));
        assertNull(LivePlaybackErrorHint.hintFor(4001, 0));
        // 2xx 不该出现在失败路径；真拿到时也不能被误判成 5xx，而是回落到错误码口径
        assertEquals("该频道暂时播不了 · 换个频道或切换播放源再试",
                LivePlaybackErrorHint.hintFor(2004, 200));
    }

    @Test
    public void parsingErrors_haveUserFacingText() {
        // 30xx 是解析层错误：源站给的不是合法 HLS（常见于返回 HTML 错误页 / 运营商插内容），
        // 换播放器也一样，只能换频道 —— 所以必须给话术，不能只靠默认诊断。
        assertTrue(LivePlaybackErrorHint.hintFor(3002, 0).contains("3002"));
        assertTrue(LivePlaybackErrorHint.hintFor(3001, 0).contains("3001"));
        assertTrue(LivePlaybackErrorHint.hintFor(3004, 0).contains("3004"));
        assertTrue(LivePlaybackErrorHint.hintFor(3002, 0).contains("换个频道"));
    }
}
