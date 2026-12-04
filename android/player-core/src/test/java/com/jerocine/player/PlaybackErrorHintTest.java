package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 播放失败话术：把 2004 / 3002 这类粗粒度错误码翻译成用户能懂、且能照做的一句话。
 *
 * <p>真实触发场景（2026-12-04 线上抽样 143 个直播频道 + 点播反馈）：
 * 移动 IPv6 OTT 源对非移动网络回 403、内蒙 nmtv 的腾讯云 txSecret 失效回 403、
 * 源站返回 HTML 错误页被当成 m3u8 解析失败（3002）。
 */
public class PlaybackErrorHintTest {

    private static String live(int code, int http) {
        return PlaybackErrorHint.hintFor(code, http, PlaybackErrorHint.NEXT_STEP_LIVE);
    }

    private static String vod(int code, int http) {
        return PlaybackErrorHint.hintFor(code, http, PlaybackErrorHint.NEXT_STEP_VOD);
    }

    @Test
    public void httpStatusWins_userCanAct() {
        String h = live(2004, 403);
        assertTrue(h.contains("403"));
        assertTrue(h.contains("换个频道"));
        assertTrue(live(2004, 401).contains("401"));
        assertTrue(live(2004, 404).contains("失效"));
        assertTrue(live(2004, 429).contains("限流"));
        assertTrue(live(2004, 503).contains("503"));
    }

    @Test
    public void errorCodeFallbackWhenNoStatus() {
        String h = live(2004, 0);
        assertTrue(h.contains("换个频道"));
        assertTrue(live(2001, 0).contains("网络"));
        assertTrue(live(2002, 0).contains("网络"));
    }

    @Test
    public void vodUsesItsOwnNextStep() {
        // 点播没有「换频道」这一说，出路文案必须分开
        assertTrue(vod(2004, 403).contains("换个片源"));
        assertTrue(vod(3002, 0).contains("换个片源"));
    }

    @Test
    public void parsingErrors_haveUserFacingText() {
        // 30xx 是解析层错误：源站给的不是合法 HLS/媒体（常见于返回 HTML 错误页），
        // 换播放器也一样，只能换内容 —— 所以必须给话术，不能只靠默认诊断。
        assertTrue(live(3002, 0).contains("3002"));
        assertTrue(live(3001, 0).contains("3001"));
        assertTrue(live(3004, 0).contains("3004"));
        assertTrue(live(3002, 0).contains("换个频道"));
    }

    @Test
    public void unknown_returnsNull_soCallerKeepsDiagnostics() {
        assertNull(live(9999, 0));
        // 2xx 不该出现在失败路径；真拿到时也不能被误判成 5xx，而是回落到错误码口径
        assertEquals("暂时播不了 · 换个频道或切换播放源再试", live(2004, 200));
        // 空 null 出路 → 用直播默认（防调用方漏传导致文案变 null）
        assertEquals("播放清单异常（3002）· 换个频道或切换播放源再试",
                PlaybackErrorHint.hintFor(3002, 0, null));
    }
}
