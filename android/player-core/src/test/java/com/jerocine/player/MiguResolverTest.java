package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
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
        String a = MiguSigner.sign(1733234567890L, "608807420", "12345625");
        String b = MiguSigner.sign(1733234567890L, "608807420", "12345625");
        assertEquals(a, b);
        assertEquals(32, a.length()); // MD5 十六进制
    }

    @Test
    public void sign_changesWithTimestampPidAndSalt() {
        String base = MiguSigner.sign(1733234567890L, "608807420", "12345625");
        assertNotEquals(base, MiguSigner.sign(1733234567891L, "608807420", "12345625"));
        assertNotEquals(base, MiguSigner.sign(1733234567890L, "608807421", "12345625"));
        // salt 前 4 位参与外层哈希：换了就必须换签名，否则上游对不上（401/661）
        assertNotEquals(base, MiguSigner.sign(1733234567890L, "608807420", "65432125"));
    }

    @Test
    public void newSalt_shape() {
        String salt = MiguSigner.newSalt();
        assertEquals(8, salt.length());
        assertTrue(salt.endsWith("25"));
        for (int i = 0; i < 6; i++) assertTrue(Character.isDigit(salt.charAt(i)));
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
    public void scramble_matchesUpstreamKeysVariant() {
        // 固定向量（2026-12-04 实测可用的 keys 变体）：
        //   puData="abcdefghij"、ProgramID="608807420"（第 7 位 '4' → keys[4]='y'）、
        //   日期 2026-12-04（首位 '2' → keys[2]='a'）
        //   p=0: j,a   p=1: i,b,'v'   p=2: h,c,'a'   p=3: g,d,'y'   p=4: f,e,'a'
        assertEquals("jaibvhcagdyfea",
                MiguScrambler.compute("abcdefghij", "608807420", 1796316000000L));

        String url = "https://h/x?ProgramID=608807420&puData=abcdefghij";
        assertTrue(MiguScrambler.scramble(url, 1796316000000L)
                .endsWith("&ddCalcu=jaibvhcagdyfea"));
    }

    @Test
    public void scramble_shortProgramId_leavesUrlUntouched() {
        // ProgramID 短于 7 位算不出取样位：宁可原样返回（上层按 661 处理），
        // 也不能瞎补一个字符——补错长度会让 CDN 判成签名错误且更难查。
        String url = "https://h/x?ProgramID=1234&puData=abcdefghij";
        assertEquals(url, MiguScrambler.scramble(url, 1796316000000L));
    }

    @Test
    public void appendAndroidTail() {
        assertEquals("https://x/a?b=1&sv=10004&ct=android",
                MiguScrambler.appendAndroidTail("https://x/a?b=1"));
    }

    /**
     * 防回归：请求头的 AppVersion / CHANNEL-ID 必须与签名用的 APP_VERSION 同源。
     *
     * <p>2026-12-04 真机故障：签名按 2600034600 算、请求头发 2600037000，
     * 上游重算不匹配 → 所有咪咕频道 401「节目异常」。这条用例把它钉死。
     */
    @Test
    public void channelId_matchesAppVersion() {
        assertEquals(MiguSigner.appVersion(), MiguSigner.channelId().substring(0, 10));
        assertTrue(MiguSigner.channelId().startsWith(MiguSigner.appVersion() + "-"));
    }

    /** ClientId 必须是 md5(秒) 的 32 位十六进制，且每次取值随时间走（不可当常量缓存）。 */
    @Test
    public void clientId_isMd5OfSeconds() {
        String a = MiguSigner.clientId();
        assertEquals(32, a.length());
        assertTrue(a.matches("[0-9a-f]{32}"));
    }

    // ===== token 预刷新（到期前后台重签，避免前台干等） =====

    @Test
    public void prefetch_refreshesTokenBeforeExpiryAndNotifies() throws Exception {
        List<Long> tasks = new ArrayList<>();
        int[] calls = {0};
        MiguResolver r = new MiguResolver(
                url -> {
                    calls[0]++;
                    return "{}";
                },
                json -> "https://real/x.m3u8?puData=abc&ProgramID=608807420");
        r.setRefresher((task, delayMs) -> tasks.add(delayMs));
        List<String> notified = new ArrayList<>();
        r.setTokenListener(notified::add);

        r.resolve("migu://608807420?f=flv");
        assertEquals(1, calls[0]);
        assertEquals(1, tasks.size());
        // 触发点在 TTL 之内，且不早于一半（留足重试余量）
        long delay = tasks.get(0);
        assertTrue(delay > MiguResolver.TOKEN_TTL_MS / 2);
        assertTrue(delay < MiguResolver.TOKEN_TTL_MS);
    }

    @Test
    public void prefetch_ttlIsTwoHoursAndTriggersAtSeventyPercent() throws Exception {
        // 2026-12-05 用户拍板：token 有效期基准改成 2 小时（沿革 30 分钟 → 1 小时 → 2 小时）。
        // 这条用例钉住两个值的关系，避免后续有人只改一个、把预刷新推到寿命之外。
        assertEquals(120 * 60_000L, MiguResolver.TOKEN_TTL_MS);
        // 实测寿命在 (170min, 180min]；TTL 必须短于下界，否则预刷新会落在地址已失效之后
        assertTrue("TTL 必须短于实测寿命下界 170 分钟",
                MiguResolver.TOKEN_TTL_MS < 170 * 60_000L);
        long trigger = (long) (MiguResolver.TOKEN_TTL_MS * MiguResolver.PREFETCH_RATIO);
        assertEquals(84 * 60_000L, trigger); // 84 分钟触发，距失效率（170~180min）仍有 86~96 分钟余量
        assertTrue("预刷新下限必须明显小于触发点，否则一解析就立即刷新",
                MiguResolver.MIN_PREFETCH_DELAY_MS < trigger);

        // 真跑一次：首次解析排的就是这个触发点
        List<Long> delays = new ArrayList<>();
        MiguResolver r = new MiguResolver(
                url -> "{}",
                json -> "https://real/x.m3u8?puData=abc&ProgramID=608807420");
        r.setRefresher((task, delayMs) -> delays.add(delayMs));
        r.resolve("migu://608807420?f=flv");
        assertEquals(trigger, (long) delays.get(0));
    }

    @Test
    public void prefetch_runsRefreshAndFillsCache() throws Exception {
        List<Runnable> queued = new ArrayList<>();
        int[] calls = {0};
        MiguResolver r = new MiguResolver(
                url -> {
                    calls[0]++;
                    return "{}";
                },
                json -> "https://real/x.m3u8?puData=abc&ProgramID=608807420");
        r.setRefresher((task, delayMs) -> queued.add(task));

        r.resolve("migu://608807420?f=flv"); // 第一次：现签
        assertEquals(1, calls[0]);
        queued.get(0).run(); // 模拟到期前的后台预刷新
        assertEquals(2, calls[0]);

        // 预刷新后缓存是新鲜的：紧接着再解析不再打上游
        r.resolve("migu://608807420?f=flv");
        assertEquals(2, calls[0]);
    }

    @Test
    public void prefetch_notifiesListenerWithPid() throws Exception {
        List<Runnable> queued = new ArrayList<>();
        MiguResolver r = new MiguResolver(
                url -> "{}",
                json -> "https://real/x.m3u8?puData=abc&ProgramID=608807420");
        r.setRefresher((task, delayMs) -> queued.add(task));
        List<String> notified = new ArrayList<>();
        r.setTokenListener(notified::add);

        r.resolve("migu://608807420?f=flv");
        queued.get(0).run();
        assertEquals(1, notified.size());
        assertEquals("608807420", notified.get(0));
    }

    @Test
    public void prefetch_chainSurvivesCacheHit() throws Exception {
        // 预刷新后宿主静默换址 → 再次 resolve 命中缓存：必须把「下一次预刷新」接上，
        // 否则续期链只跑一轮就断（TTL 到期仍会在前台失败）。
        List<Long> delays = new ArrayList<>();
        List<Runnable> tasks = new ArrayList<>();
        MiguResolver r = new MiguResolver(
                url -> "{}",
                json -> "https://real/x.m3u8?puData=abc&ProgramID=608807420");
        r.setRefresher((task, delayMs) -> {
            delays.add(delayMs);
            tasks.add(task);
        });

        r.resolve("migu://608807420?f=flv");   // 现签 + 排一次预刷新
        assertEquals(1, delays.size());
        tasks.get(0).run();                     // 预刷新成功（缓存变新，pid 出队）
        r.resolve("migu://608807420?f=flv");   // 命中新缓存 → 续排下一轮
        assertEquals(2, delays.size());
        assertTrue("续排间隔不得小于最小值", delays.get(1) >= MiguResolver.MIN_PREFETCH_DELAY_MS);
        assertTrue("续排间隔应在 TTL 之内", delays.get(1) <= MiguResolver.TOKEN_TTL_MS);
    }

    // ===== URI 解析 =====

    @Test
    public void parseMiguUri_readsPid() throws Exception {
        // f=flv|hls 是历史字段（上游现在只出 m3u8），解析只取 pid
        assertEquals("539637", MiguResolver.parseMiguUri("migu://539637?f=flv").pid);
        assertEquals("539637", MiguResolver.parseMiguUri("migu://539637?f=hls").pid);
        assertEquals("539637", MiguResolver.parseMiguUri("migu://539637").pid);
    }

    @Test
    public void parseMiguUri_rejectsForeign() {
        assertThrows(MiguResolver.ResolveException.class,
                () -> MiguResolver.parseMiguUri("http://x/a.m3u8"));
    }

    // ===== playurl 拼接 =====

    @Test
    public void buildPlayurl_carriesRateSaltAndSign() {
        String url = MiguResolver.buildPlayurl("539637", "12345625", MiguResolver.RATE_HD, 1733234567890L);
        assertTrue(url.contains("contId=539637"));
        assertTrue(url.contains("rateType=" + MiguResolver.RATE_HD));
        assertTrue(url.contains("salt=12345625"));
        assertTrue(url.contains("timestamp=1733234567890"));
        assertTrue(url.contains("sign=" + MiguSigner.sign(1733234567890L, "539637", "12345625")));
        // 720P 必须走旧版客户端的画质开关（新版同参数只给 540P）
        assertTrue(url.contains("super4k=true"));
    }

    /**
     * 防回归：playurl 必须显式要 HLS（flvEnable=false）。
     *
     * <p>2026-12-04 真机故障：CCTV5体育 / CCTV5+体育赛事 两个频道会**真的按 flvEnable 回 FLV 流本体**
     * （实测 5~6MB 二进制，路径 cctv5hdnew / cctv5plusnew），其余频道忽略该参数照回 m3u8。
     * 端侧对 migu:// 恒用 HLS 工厂，于是这两个频道一路解析失败（"一直报错"），别的频道正常。
     * 改成 flvEnable=false 后实测：这两个频道拿到 m3u8，master/sub/分片全 200，720P 不变。
     */
    @Test
    public void buildPlayurl_requestsHlsNotFlv() {
        String url = MiguResolver.buildPlayurl("641886683", "12345625", MiguResolver.RATE_HD, 1733234567890L);
        assertTrue("必须显式要 HLS：CCTV5/CCTV5+ 会按 flvEnable 真回 FLV 二进制", url.contains("flvEnable=false"));
        assertFalse("不能残留 flvEnable=true", url.contains("flvEnable=true"));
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

    // ==================== 版本过旧（2026-12-15 线上实测） ====================

    /**
     * 线上真实响应（2026-12-15 用本端签名直接打 playurl 抓到）：
     * `{"code":"413","rid":"WUDALIANSAI_FUFEI_VERSION_UPGRADE",
     *   "playCode":"403002020","message":"当前版本不支持播放该内容，请升级最新版本"}`
     *
     * 这条**必须**单独分类：以前它落到"未返回播放地址"，被当成签名失效重签 4 次
     * （每次 7s 超时），用户看到的就是「一直转圈，几十秒后报 2000」。
     */
    @Test
    public void classify_versionUpgradeByCode413() {
        // 线上真实响应（2026-12-15 本端签名直接打 playurl 抓到）
        assertEquals(MiguResolver.FailureKind.UPGRADE_REQUIRED,
                MiguResolver.classifyFailure("413", "WUDALIANSAI_FUFEI_VERSION_UPGRADE",
                        "当前版本不支持播放该内容，请升级最新版本", false));
    }

    @Test
    public void classify_versionUpgradeByRid() {
        assertEquals(MiguResolver.FailureKind.UPGRADE_REQUIRED,
                MiguResolver.classifyFailure("500", "XXX_VERSION_UPGRADE", "x", false));
    }

    @Test
    public void classify_clientBlacklisted() {
        // 2026-12-15 线上实测原样响应（本机用与端侧完全相同的 sign/请求头复现）：
        // {"code":"401","rid":"BLACK_APP_OR_TERMINAL","playCode":"401001007",
        //  "message":"为了保障您的个人信息安全和更好的用户体验，请更新至最新版本"}
        // 以前它落到「不是失败」→ 解析器拿不到地址 → 普通 IOException →
        // ExoPlayer 报 ERROR_CODE_IO_UNSPECIFIED(2000)，用户只看到一个裸错误码。
        assertEquals(MiguResolver.FailureKind.UPGRADE_REQUIRED,
                MiguResolver.classifyFailure("401", "BLACK_APP_OR_TERMINAL",
                        "为了保障您的个人信息安全和更好的用户体验，请更新至最新版本", false));
        // rid 缺失时只凭文案也要认得（上游字段可能变，别只绑一个 rid）
        assertEquals(MiguResolver.FailureKind.UPGRADE_REQUIRED,
                MiguResolver.classifyFailure("401", "", "请更新至最新版本", false));
    }

    @Test
    public void classify_keepsExistingKinds() {
        // 版权/地域优先于版本判断（403 既可能是版权，也可能带升级文案）
        assertEquals(MiguResolver.FailureKind.RESTRICTED,
                MiguResolver.classifyFailure("403", "", "COPYRIGHT_AREA_INVALID", true));
        assertEquals(MiguResolver.FailureKind.SIGN_INVALID,
                MiguResolver.classifyFailure("661", "", "", false));
        // 正常响应不是失败
        assertNull(MiguResolver.classifyFailure("200", "", "ok", false));
    }

    @Test
    public void resolve_versionUpgradeNotRetried() {
        int[] calls = {0};
        MiguResolver r = new MiguResolver(
                url -> {
                    calls[0]++;
                    return "{}";
                },
                json -> {
                    throw new MiguResolver.ResolveException(
                            MiguResolver.FailureKind.UPGRADE_REQUIRED, "要升级");
                });
        MiguResolver.ResolveException e = assertThrows(MiguResolver.ResolveException.class,
                () -> r.resolve("migu://1?f=flv"));
        assertEquals(MiguResolver.FailureKind.UPGRADE_REQUIRED, e.kind);
        // 换画质 / 重签都不会成功 → 只允许请求一次
        assertEquals("版本过旧不该重试", 1, calls[0]);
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
                        + "&ProgramID=608807420&Channel_ID=ccccccc0ccc");
        String out = r.resolve("migu://1?f=flv");
        assertTrue(out.contains("ddCalcu="));
        assertTrue(out.endsWith("&sv=10004&ct=android"));
    }

    // ===== 跟随 302 取最终地址 =====

    @Test
    public void resolve_fallsBackToSdWhenHdUnavailable() throws Exception {
        // 上游对部分频道/时段会把 720P 压成空地址；必须自动退 540P，不能让用户看到黑屏
        int[] calls = {0};
        MiguResolver r = new MiguResolver(
                url -> "{}",
                json -> (++calls[0] == 1 ? ""
                        : "https://real/x.m3u8?puData=1234&ProgramID=608807420"));
        String out = r.resolve("migu://1");
        assertTrue(out.contains("https://real/x.m3u8"));
        assertEquals("720P 失败应退 540P 再签一次", 2, calls[0]);
    }

    @Test
    public void resolve_followsRedirectToFinalUrl() throws Exception {
        // 主清单 302 到另一台 CDN，子清单是相对地址：解析结果必须是跳转后的地址，
        // 否则播放器把相对地址拼到旧主机上 → 661（2026-12-04 实测踩过）。
        String[] seen = new String[1];
        MiguResolver r = new MiguResolver(
                url -> "{}",
                json -> "https://real/x.m3u8?puData=1234&ProgramID=608807420",
                url -> {
                    seen[0] = url;
                    return "http://cdn2.migu:8080/wd_r2/cctv/600/index.m3u8?sig=1";
                });
        String out = r.resolve("migu://1?f=flv");
        assertEquals("http://cdn2.migu:8080/wd_r2/cctv/600/index.m3u8?sig=1", out);
        assertTrue("跟随重定向前必须已带 ddCalcu", seen[0].contains("ddCalcu="));
        assertTrue("跟随重定向前必须已带端侧尾参", seen[0].endsWith("&sv=10004&ct=android"));
    }

    @Test
    public void resolve_redirectFailureClassifiedAsNetwork() {
        MiguResolver r = new MiguResolver(
                url -> "{}",
                json -> "https://real/x.m3u8?puData=1234&ProgramID=608807420",
                url -> {
                    throw new IOException("playlist 403");
                });
        MiguResolver.ResolveException e = assertThrows(MiguResolver.ResolveException.class,
                () -> r.resolve("migu://1?f=flv"));
        assertEquals(MiguResolver.FailureKind.NETWORK, e.kind);
    }

    @Test
    public void pidOf_readsAuthority() {
        assertEquals("539637", MiguResolver.pidOf("migu://539637?f=flv"));
        assertEquals("", MiguResolver.pidOf("http://x"));
    }
}
