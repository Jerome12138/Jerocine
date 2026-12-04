package com.jerocine.player;

import java.io.UnsupportedEncodingException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;

/**
 * 咪咕 playurl 签名（纯函数，无 Android 依赖，JVM 可测）。
 *
 * <p>为什么签名只能在设备侧做（方案 §5.1）：服务器在新加坡，调 playurl 实测
 * {@code 403 COPYRIGHT_AREA_INVALID} —— 这是**地域**限制，不是签名问题；
 * 服务端转发直播属明确不做项。所以签名 + 取流只能在原生端完成。
 *
 * <p>算法（2026-12-04 实测，来源 wjjxqx/migu-live-source 的「旧版 720P」链路）：
 * <pre>
 *   appVersion = "2600034600"          // 旧版客户端；新版只给 540P
 *   salt       = 6 位随机数字 + "25"    // 8 位，参与 suffix
 *   inner      = md5(timestamp + pid + appVersion[0..8])
 *   sign       = md5(inner + "2cac4f2c6c3346a5b34e085725ef7e33migu" + salt[0..4])
 * </pre>
 *
 * <p><b>为什么不用新版客户端（2600037000）</b>：新版即使 `rateType=3` 也只回
 * 「标清 540P」（实测 codeRate 75），旧版同样参数回「高清 720P」（codeRate 150）。
 * 1080P（`rateType=4`）要会员，一律 409，所以**免费能拿到的最高就是 720P**。
 *
 * <p>这些常量本就随 App 公开（反编译即可得），写死在端上不产生泄密增量；
 * 若上游改算法需要发版，再考虑改成接口下发（方案 §5.5）。
 */
public final class MiguSigner {

    /** 旧版客户端版本号（8 位参与内层哈希，10 位整体作为 AppVersion 头）。 */
    static final String APP_VERSION = "2600034600";

    /**
     * 与 {@link #APP_VERSION} 配套的客户端渠道 id（请求头 {@code X-UP-CLIENT-CHANNEL-ID}）。
     *
     * <p>**必须与 APP_VERSION 同源**：上游会用请求头里的 AppVersion 去重算签名，
     * 两者不一致就回 {@code 401 CHECK_ENCRY_NOT_MATCH}（"节目异常"）。
     * 2026-12-04 真机故障就是这么来的：签名写 4600、请求头写 7000，所有咪咕频道全挂。
     */
    static final String CHANNEL_ID = APP_VERSION + "-99000-201600010010028";
    /** 旧版外层哈希的固定前缀（后面拼 salt 前 4 位）。 */
    static final String KEY_PREFIX = "2cac4f2c6c3346a5b34e085725ef7e33migu";
    /** salt 固定后两位。 */
    private static final String SALT_TAIL = "25";
    private static final SecureRandom RANDOM = new SecureRandom();

    private MiguSigner() {}

    /** 生成一个 salt（6 位随机数字 + "25"，共 8 位）。 */
    static String newSalt() {
        int n = RANDOM.nextInt(1_000_000);
        StringBuilder sb = new StringBuilder(8);
        String digits = Integer.toString(n);
        for (int i = digits.length(); i < 6; i++) sb.append('0');
        sb.append(digits).append(SALT_TAIL);
        return sb.toString();
    }

    /**
     * 计算签名。
     *
     * @param timestampMs 毫秒时间戳（与请求里的 timestamp **必须是同一个值**，
     *                    否则上游算出来对不上，表现为 401/661/空地址）
     * @param pid         频道 pID
     * @param salt        本次请求的 salt（见 {@link #newSalt()}），必须与 URL 里的一致
     */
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

    public static String sign(long timestampMs, String pid, String salt) {
        String inner = md5(timestampMs + (pid == null ? "" : pid) + APP_VERSION.substring(0, 8));
        String suffix = KEY_PREFIX + (salt == null || salt.length() < 4 ? "" : salt.substring(0, 4));
        return md5(inner + suffix);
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
