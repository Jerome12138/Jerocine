package com.jerocine.player;

import java.io.UnsupportedEncodingException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 咪咕 playurl 签名（纯函数，无 Android 依赖，JVM 可测）。
 *
 * <p>为什么签名只能在设备侧做（方案 §5.1）：服务器在新加坡，调 playurl 实测
 * {@code 403 COPYRIGHT_AREA_INVALID} —— 这是**地域**限制，不是签名问题；
 * 服务端转发直播属明确不做项。所以签名 + 取流只能在原生端完成。
 *
 * <p>算法（2026-12-02 实测）：
 * <pre>
 *   sign = md5( md5(ts + pid + "26000370") + "3ce941cc3cbc40528bfd1c64f9fdf6c0migu0123" )
 * </pre>
 *
 * <p>这些常量本就随 App 公开（反编译即可得），写死在端上不产生泄密增量；
 * 若上游改算法需要发版，再考虑改成接口下发（方案 §5.5）。
 */
public final class MiguSigner {

    /** 参与内层哈希的固定盐（AppVersion 同源）。 */
    static final String SALT = "26000370";
    /** 外层哈希的固定密钥。 */
    static final String KEY = "3ce941cc3cbc40528bfd1c64f9fdf6c0migu0123";

    private MiguSigner() {}

    /**
     * 计算签名。
     *
     * @param timestampMs 毫秒时间戳（与请求里带的 timestamp **必须是同一个值**，
     *                    否则上游算出来对不上，表现为 661/空地址）
     * @param pid         频道 pID
     */
    public static String sign(long timestampMs, String pid) {
        String inner = md5(timestampMs + (pid == null ? "" : pid) + SALT);
        return md5(inner + KEY);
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
