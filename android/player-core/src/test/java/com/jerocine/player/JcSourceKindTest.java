package com.jerocine.player;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * JcSourceKind 媒体源分派单测。
 *
 * <p>两条铁律：① 现有源一个都不能被打断 —— 无后缀/m3u8 必须仍走 HLS；
 * ② .flv/.ts 这类容器直连必须走 Progressive（阶段 0 的收益点）。
 */
public class JcSourceKindTest {

    private static JcSourceKind.Kind kind(String uri) {
        return JcSourceKind.decide(uri);
    }

    // ===== 必须保持 HLS（回归红线） =====

    @Test
    public void m3u8_isHls() {
        assertEquals(JcSourceKind.Kind.HLS, kind("http://s/live/cctv1.m3u8"));
    }

    @Test
    public void noSuffix_isHls() {
        // 现网大量「无后缀但返回 m3u8」的源 —— 改成嗅探会把它们全打断
        assertEquals(JcSourceKind.Kind.HLS, kind("http://s/live/cctv1"));
        assertEquals(JcSourceKind.Kind.HLS, kind("http://s/live/"));
        assertEquals(JcSourceKind.Kind.HLS, kind("http://s"));
    }

    @Test
    public void nullOrEmpty_isHls() {
        assertEquals(JcSourceKind.Kind.HLS, kind(null));
        assertEquals(JcSourceKind.Kind.HLS, kind(""));
        assertEquals(JcSourceKind.Kind.HLS, kind("   "));
    }

    @Test
    public void unknownSuffix_isHls() {
        assertEquals(JcSourceKind.Kind.HLS, kind("http://s/live/a.txt"));
        assertEquals(JcSourceKind.Kind.HLS, kind("http://s/live/a.json"));
    }

    @Test
    public void dotBeforeSlash_isNotExtension() {
        // /a.b/c 的 .b 属于目录名，不是文件扩展名
        assertEquals(JcSourceKind.Kind.HLS, kind("http://s/a.b/c"));
    }

    @Test
    public void trailingDot_isNoExtension() {
        assertEquals(JcSourceKind.Kind.HLS, kind("http://s/live/a."));
    }

    @Test
    public void suffixOnlyInQuery_isHls() {
        // 关键：不能因为 query 里出现 .flv 就误判
        assertEquals(JcSourceKind.Kind.HLS, kind("http://s/live?next=a.flv"));
    }

    // ===== 容器直连（阶段 0 的收益点） =====

    @Test
    public void flv_isProgressive() {
        assertEquals(JcSourceKind.Kind.PROGRESSIVE, kind("http://s/live/cctv1.flv"));
    }

    @Test
    public void ts_isProgressive() {
        assertEquals(JcSourceKind.Kind.PROGRESSIVE, kind("http://s/live/cctv1.ts"));
    }

    @Test
    public void mp4_mkv_m4a_areProgressive() {
        assertEquals(JcSourceKind.Kind.PROGRESSIVE, kind("http://s/v/a.mp4"));
        assertEquals(JcSourceKind.Kind.PROGRESSIVE, kind("http://s/v/a.mkv"));
        assertEquals(JcSourceKind.Kind.PROGRESSIVE, kind("http://s/v/a.m4a"));
    }

    @Test
    public void uppercaseSuffix_isProgressive() {
        assertEquals(JcSourceKind.Kind.PROGRESSIVE, kind("http://s/live/CCTV1.FLV"));
        assertEquals(JcSourceKind.Kind.PROGRESSIVE, kind("http://s/live/CCTV1.Ts"));
    }

    @Test
    public void flvWithQuery_isProgressive() {
        // 带签名的直播地址：后缀在 query 之前，仍须判对
        assertEquals(JcSourceKind.Kind.PROGRESSIVE, kind("http://s/live/a.flv?token=abc&ts=1"));
    }

    @Test
    public void flvWithFragment_isProgressive() {
        assertEquals(JcSourceKind.Kind.PROGRESSIVE, kind("http://s/live/a.flv#frag"));
    }

    // ===== 咪咕虚拟地址 =====
    //
    // 2026-12-04 起端侧对 migu:// **恒按 HLS**：上游只回 m3u8，地址里的 f= 是历史字段。
    // 这里刻意把 f=flv 也钉为 HLS —— 判成 PROGRESSIVE 会把 m3u8 喂给 FLV 解封装器。

    @Test
    public void miguFlv_stillHls() {
        assertEquals(JcSourceKind.Kind.HLS, kind("migu://539637?f=flv"));
    }

    @Test
    public void miguHls_isHls() {
        assertEquals(JcSourceKind.Kind.HLS, kind("migu://539637?f=hls"));
    }

    @Test
    public void miguWithoutFormat_isHls() {
        // 缺省也是 HLS（上游只回 m3u8），不再回退 FLV
        assertEquals(JcSourceKind.Kind.HLS, kind("migu://539637"));
    }

    @Test
    public void miguCaseInsensitive() {
        assertEquals(JcSourceKind.Kind.HLS, kind("MIGU://539637?f=HLS"));
        // f=FLV 也走 HLS（上游只回 m3u8），这里同时验证方案/参数名的大小写不敏感
        assertEquals(JcSourceKind.Kind.HLS, kind("Migu://539637?f=FLV"));
    }
}
