package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 咪咕签名 / 扰码 / 解析单测。
 *
 * <p>这三段一旦算错，表现都是「频道点开就黑屏/403」，且线上很难看出是签名还是网络问题 ——
 * 所以算法与失败分类都必须钉死。
 */
public class MiguResolverTest {

    // ===== 签名 =====

    @Test
    public void sign_isStable() {
        // 同输入必须同输出（否则连重签兜底都不可靠）
        String a = MiguSigner.sign(1733234567890L, "608807420");
        String b = MiguSigner.sign(1733234567890L, "608807420");
        assertEquals(a, b);
        assertEquals(32, a.length()); // MD5 十六进制
    }

    @Test
    public void sign_changesWithTimestampAndPid() {
        String base = MiguSigner.sign(1733234567890L, "608807420");
        assertNotEquals(base, MiguSigner.sign(1733234567891L, "608807420"));
        assertNotEquals(base, MiguSigner.sign(1733234567890L, "608807421"));
    }

    @Test
    public void md5_matchesKnownVector() {
        // MD5("abc") = 900150983cd24fb0d6963f7d28e17f72 —— 固定向量，防实现漂移
        assertEquals("900150983cd24fb0d6963f7d28e17f72", MiguSigner.md5("abc"));
    }

    // ===== 扰码 =====

    @Test
    public void scramble_idempotent() {
        String url = "https://h5live/x.m3u8?userid=abcdefg&timestamp=1234567890&ProgramID=ppppppp"
                + "&Channel_ID=cccccccccccc&puData=0123456789";
        String once = MiguScrambler.scramble(url);
        String twice = MiguScrambler.scramble(once);
        assertEquals(once, twice); // 已带 ddCalcu 不再叠加
        assertTrue(once.contains("ddCalcu="));
    }

    @Test
    public void scramble_withoutPuData_untouched() {
        String url = "https://h5live/x.m3u8?userid=a&timestamp=b";
        assertEquals(url, MiguScrambler.scramble(url));
    }

    @Test
    public void scramble_usesDocumentedPositions() {
        // 固定输入 → 固定输出，四个取样位全部走一遍：
        //   u=userid[2]='c'  l=timestamp[6]='7'  c=ProgramID[2]='0'  f=Channel_ID[len-4]='0'
        // puData="abcdefghij"，两端交替取并在 p=1/2/3/4 后各插入 u/l/c/f。
        String url = "https://h/x?userid=abcd&timestamp=1234567890&ProgramID=pp0pp&"
                + "Channel_ID=ccccccc0ccc&puData=abcdefghij";
        String out = MiguScrambler.scramble(url);
        String dd = out.substring(out.indexOf("ddCalcu=") + 8);
        assertEquals("jaibchc7gd0fe0", dd);
    }

    @Test
    public void appendAndroidTail() {
        assertEquals("https://x/a?b=1&sv=10004&ct=android",
                MiguScrambler.appendAndroidTail("https://x/a?b=1"));
    }

    // ===== URI 解析 =====

    @Test
    public void parseMiguUri_flvAndHls() throws Exception {
        MiguResolver.Parsed flv = MiguResolver.parseMiguUri("migu://539637?f=flv");
        assertEquals("539637", flv.pid);
        assertTrue(flv.flv);

        MiguResolver.Parsed hls = MiguResolver.parseMiguUri("migu://539637?f=hls");
        assertFalse(hls.flv);
    }

    @Test
    public void parseMiguUri_defaultsToFlv() throws Exception {
        assertTrue(MiguResolver.parseMiguUri("migu://539637").flv);
    }

    @Test
    public void parseMiguUri_rejectsForeign() {
        assertThrows(MiguResolver.ResolveException.class,
                () -> MiguResolver.parseMiguUri("http://x/a.m3u8"));
    }

    // ===== playurl 拼接 =====

    @Test
    public void buildPlayurl_carriesFlvFlag() {
        String flv = MiguResolver.buildPlayurl("539637", true, 1733234567890L);
        assertTrue(flv.contains("contId=539637"));
        assertTrue(flv.contains("flvEnable=true"));
        assertTrue(flv.contains("timestamp=1733234567890"));
        assertTrue(flv.contains("sign=" + MiguSigner.sign(1733234567890L, "539637")));

        String hls = MiguResolver.buildPlayurl("539637", false, 1L);
        // 回落链路的关键：要 HLS 就必须 flvEnable=false，否则上游还回 FLV
        assertTrue(hls.contains("flvEnable=false"));
    }

    // ===== 解析流程（注入替身，不碰网络） =====

    @Test
    public void resolve_cachesWithinTtl() throws Exception {
        List<String> calls = new ArrayList<>();
        MiguResolver r = new MiguResolver(
                url -> {
                    calls.add(url);
                    return "{}";
                },
                json -> "https://real/x.m3u8?puData=abc");
        String first = r.resolve("migu://1?f=flv");
        String second = r.resolve("migu://1?f=flv");
        assertEquals(first, second);
        assertEquals(1, calls.size()); // 60s 内复用，不再签
    }

    @Test
    public void resolve_networkFailureClassified() {
        MiguResolver r = new MiguResolver(
                url -> {
                    throw new IOException("boom");
                },
                json -> "unused");
        MiguResolver.ResolveException e = assertThrows(MiguResolver.ResolveException.class,
                () -> r.resolve("migu://1?f=flv"));
        assertEquals(MiguResolver.FailureKind.NETWORK, e.kind);
    }

    @Test
    public void resolve_restrictedNotRetried() {
        int[] calls = {0};
        MiguResolver r = new MiguResolver(
                url -> {
                    calls[0]++;
                    return "{}";
                },
                json -> {
                    throw new MiguResolver.ResolveException(
                            MiguResolver.FailureKind.RESTRICTED, "版权");
                });
        MiguResolver.ResolveException e = assertThrows(MiguResolver.ResolveException.class,
                () -> r.resolve("migu://1?f=flv"));
        assertEquals(MiguResolver.FailureKind.RESTRICTED, e.kind);
        assertEquals("版权受限不该重试", 1, calls[0]);
    }

    @Test
    public void resolve_signInvalidRetriesOnce() throws Exception {
        int[] calls = {0};
        MiguResolver r = new MiguResolver(
                url -> {
                    calls[0]++;
                    return "{}";
                },
                json -> {
                    if (calls[0] == 1) {
                        throw new MiguResolver.ResolveException(
                                MiguResolver.FailureKind.SIGN_INVALID, "661");
                    }
                    return "https://real/ok.flv?puData=z";
                });
        String out = r.resolve("migu://1?f=flv");
        assertTrue(out.contains("https://real/ok.flv"));
        assertEquals("签名失效应重签一次", 2, calls[0]);
    }

    @Test
    public void resolve_appendsScrambleAndAndroidTail() throws Exception {
        MiguResolver r = new MiguResolver(
                url -> "{}",
                json -> "https://real/x.m3u8?puData=1234&userid=abcd&timestamp=1234567890"
                        + "&ProgramID=pp0pp&Channel_ID=ccccccc0ccc");
        String out = r.resolve("migu://1?f=flv");
        assertTrue(out.contains("ddCalcu="));
        assertTrue(out.endsWith("&sv=10004&ct=android"));
    }

    // ===== FLV 起播失败 → HLS 回落（方案 §5.4） =====

    @Test
    public void forceHls_switchesFormatOnNextResolve() throws Exception {
        List<String> urls = new ArrayList<>();
        MiguResolver r = new MiguResolver(
                url -> {
                    urls.add(url);
                    return "{}";
                },
                json -> "https://real/x?puData=z");
        r.resolve("migu://123?f=flv");
        assertTrue("首次应请求 FLV", urls.get(0).contains("flvEnable=true"));

        r.forceHls("123");
        r.resolve("migu://123?f=flv"); // 地址仍写着 flv，但已被判定要回落
        assertTrue("回落应改用 HLS 重签", urls.get(urls.size() - 1).contains("flvEnable=false"));
    }

    @Test
    public void isFlvRequest_and_pidOf() {
        assertTrue(MiguResolver.isFlvRequest("migu://539637?f=flv"));
        assertTrue(MiguResolver.isFlvRequest("migu://539637"));
        assertFalse(MiguResolver.isFlvRequest("migu://539637?f=hls"));
        assertFalse(MiguResolver.isFlvRequest("http://x/a.m3u8"));
        assertEquals("539637", MiguResolver.pidOf("migu://539637?f=flv"));
        assertEquals("", MiguResolver.pidOf("http://x"));
    }

    // ===== 回落后的「有效封装」判定 =====

    @Test
    public void effectiveKind_forcedHlsWins() {
        // 地址串还写着 f=flv，但已回落到 HLS：必须按 HLS 建媒体源，
        // 否则 m3u8 会被喂给 FLV 解封装器（解析必败、表现为「切了格式还是黑屏」）。
        assertEquals(JcSourceKind.Kind.PROGRESSIVE,
                JcMediaSourceFactory.effectiveKind("migu://1?f=flv", false));
        assertEquals(JcSourceKind.Kind.HLS,
                JcMediaSourceFactory.effectiveKind("migu://1?f=flv", true));
    }

    @Test
    public void effectiveKind_nonMiguUnaffected() {
        assertEquals(JcSourceKind.Kind.HLS,
                JcMediaSourceFactory.effectiveKind("http://x/a.m3u8", false));
        assertEquals(JcSourceKind.Kind.PROGRESSIVE,
                JcMediaSourceFactory.effectiveKind("http://x/a.flv", false));
    }
}
