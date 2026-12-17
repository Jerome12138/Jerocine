package com.jerocine.player;

import java.io.UnsupportedEncodingException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;

/**
 * 咪咕 playurl 签名（纯函数，无 Android 依赖，JVM 可测）。
 *
 * <p>方案 C（2026-12-17 用户定）：**本地签名 + 常量由服务器下发**。
 * 签名在端侧本地算（无每频道请求，消除跨境 RTT）；签名常量通过
 * {@code GET /live/migu/sign-config} 下发，上游改常量时只改服务端，
 * 安卓下次拉配置即生效，不必更 APK。
 *
 * <p>为什么签名必须在设备侧算（而非服务器算签名）：服务器在新加坡，调 playurl 实测
 * {@code 403 COPYRIGHT_AREA_INVALID} —— 这是**地域**限制，不是签名问题；
 * 而签名是纯计算、不绑定计算方 IP，客户端在国内取流即可。本地算签名零网络开销。
 *
 * <p>算法（2026-12-04 实测，来源 wjjxqx/migu-live-source 的「旧版 720P」链路）：
 * <pre>
 *   appVersion = "2600034600"          // 旧版客户端；新版只给 540P
 *   salt       = 6 位随机数字 + saltTail // 8 位，参与 suffix
 *   inner      = md5(timestamp + pid + appVersion[0..8])
 *   sign       = md5(inner + keyPrefix + salt[0..4])
 * </pre>
 *
 * <p><b>为什么不缓存签名</b>：签名绑定 timestamp，上游对 timestamp 有时效校验
 * （实测约 5~30min）。缓存签名需同步缓存其绑定的 timestamp 并在 playurl 里复用，
 * 引入正确性风险；本地算签名本身是纯计算、微秒级，无需缓存。
 *
 * <p>这些常量本就随 App 公开（反编译即得），写死在端上不产生泄密增量；
 * 做成可下发是为了上游变更时不必发版。
 */
public final class MiguSigner {

    /** 渠道 id 后缀（固定，仅 appVersion 参与拼接）。 */
    static final String CHANNEL_SUFFIX = "-99000-201600010010028";

    /** 签名常量（默认值 = 当前已知可用常量；可被服务器下发覆盖）。 */
    private static volatile String appVersion = "2600034600";
    private static volatile String keyPrefix = "2cac4f2c6c3346a5b34e085725ef7e33migu";
    private static volatile String saltTail = "25";

    private static final SecureRandom RANDOM = new SecureRandom();

    private MiguSigner() {}

    /**
     * 用服务器下发的配置更新签名常量。
     *
     * <p>任一字段为空/非法则忽略该字段，保留原值（宁缺勿错：下发残缺配置不致签名全错）。
     * 线程安全：调用后所有 {@link #sign} 立即使用新值。
     */
    public static synchronized void updateConfig(String appVersion, String keyPrefix, String saltTail) {
        if (appVersion != null && !appVersion.isEmpty()
                && appVersion.length() >= 8) {
            MiguSigner.appVersion = appVersion;
        }
        if (keyPrefix != null && !keyPrefix.isEmpty()) {
            MiguSigner.keyPrefix = keyPrefix;
        }
        if (saltTail != null && !saltTail.isEmpty()) {
            MiguSigner.saltTail = saltTail;
        }
    }

    /** 生成一个 salt（6 位随机数字 + saltTail，共 8 位）。 */
    static String newSalt() {
        int n = RANDOM.nextInt(1_000_000);
        StringBuilder sb = new StringBuilder(8);
        String digits = Integer.toString(n);
        for (int i = digits.length(); i < 6; i++) sb.append('0');
        sb.append(digits).append(saltTail);
        return sb.toString();
    }

    /**
     * 请求头 {@code ClientId} 的取值：{@code md5(unix 秒)}。
     *
     * <p>2026-12-04 实测：**少了这个头上游只给「标清 540P」**，带上同样的签名/参数才回
     * 「高清 720P」（codeRate 150，路径 /1200/）。它不参与签名计算 —— 是纯请求头校验，
     * 所以以前「能播但只有 540P」一直没被发现成 bug。
     * 取值随秒变化，所以每次取流现算，不能缓存成常量。
     */
    public static String clientId() {
        return md5(String.valueOf(System.currentTimeMillis() / 1000L));
    }

    /**
     * 计算签名（使用当前配置的常量）。
     *
     * @param timestampMs 毫秒时间戳（与请求里的 timestamp **必须是同一个值**，
     *                    否则上游算出来对不上，表现为 401/661/空地址）
     * @param pid         频道 pID
     * @param salt        本次请求的 salt（见 {@link #newSalt()}），必须与 URL 里的一致
     */
    public static String sign(long timestampMs, String pid, String salt) {
        String inner = md5(timestampMs + (pid == null ? "" : pid) + appVersion.substring(0, 8));
        String suffix = keyPrefix + (salt == null || salt.length() < 4 ? "" : salt.substring(0, 4));
        return md5(inner + suffix);
    }

    /** 当前生效的 appVersion（测试/日志用）。 */
    public static String appVersion() {
        return appVersion;
    }

    /** 与 appVersion 配套的渠道 id（请求头 {@code X-UP-CLIENT-CHANNEL-ID}，必须与 appVersion 同源）。 */
    public static String channelId() {
        return appVersion + CHANNEL_SUFFIX;
    }

    /** 小写十六进制 MD5。 */
    static String md5(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException | UnsupportedEncodingException e) {
            // MD5/UTF-8 是 JDK 必备算法，走到这里说明运行环境异常
            throw new IllegalStateException("MD5 不可用", e);
        }
    }
}
