package com.jerocine.player;

import java.io.UnsupportedEncodingException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;

/**
 * 咪咕 playurl 签名（纯函数，无 Android 依赖，JVM 可测）。
 *
 * <p>方案 C 形态 1（2026-12-17 用户定）：**本地签名 + 算法模板与常量由服务器下发**。
 * 签名在端侧本地算（无每频道请求，消除跨境 RTT）；签名算法结构（表达式）与常量
 * 通过 {@code GET /live/migu/sign-config} 下发。上游改常量或**取值结构**
 * （如改哈希拼接顺序、改切片下标）时只改服务端，安卓下次拉配置即生效，不必更 APK。
 *
 * <p><b>版本门控</b>：配置带 {@code version}（算法结构版本号，**纯数字**）。本类支持
 * {@link #MAX_SUPPORTED_VERSION} 及以下版本，比较用**数字**而非字符串字典序
 * （避免 "10".compareTo("2") < 0 的多位数坑）。当服务端算法结构超出客户端可解析范围
 * 而 bump 版本号时，{@link #sign} 抛 {@link NeedUpgradeException}，上层据此明确提示
 * 「需升级 App」—— 绝不用旧模板硬算一个注定失败的签名。
 *
 * <p><b>为什么签名必须在设备侧算</b>：服务器在新加坡，调 playurl 实测
 * {@code 403 COPYRIGHT_AREA_INVALID} —— 这是**地域**限制，不是签名问题；
 * 而签名是纯计算、不绑定计算方 IP，客户端在国内取流即可。本地算签名零网络开销。
 *
 * <p>算法模板（表达式形式，由服务端下发，当前默认）：
 * <pre>
 *   inner = md5(ts + pid + appVer[0:8])
 *   sign  = md5(inner + prefix + salt[0:4])
 * </pre>
 *
 * <p>表达式语法：{@code md5(项 + 项 ...)}，项为变量名或 {@code var[start:end]} 切片。
 * 可用变量：{@code ts} / {@code pid} / {@code salt} / {@code inner}（内层结果）；
 * 常量引用：{@code appVer}（= appVersion 常量）、{@code prefix}（= keyPrefix 常量）。
 *
 * <p>为什么不缓存签名：签名绑定 timestamp，上游对 timestamp 有时效校验（实测约
 * 5~30min）。本地算签名是纯计算、微秒级，无需缓存。
 */
public final class MiguSigner {

    /** 渠道 id 后缀（固定，仅 appVersion 参与拼接）。 */
    static final String CHANNEL_SUFFIX = "-99000-201600010010028";

    /**
     * 客户端支持的**算法结构版本上限**。
     * 服务端配置的 version 超过此值时，本类无法解析，{@link #sign} 抛 NeedUpgradeException。
     * 当上游算法结构变化超出本上限支持范围时，需发新版客户端、抬升此值。
     */
    static final String MAX_SUPPORTED_VERSION = "2";

    /** 版本号数字比较：服务端 version 是否超过客户端支持上限（见 {@link #sign}）。 */
    private static boolean versionExceeds(String version) {
        if (version == null || version.isEmpty()) return false;
        try {
            return Integer.parseInt(version.trim())
                    > Integer.parseInt(MAX_SUPPORTED_VERSION.trim());
        } catch (NumberFormatException e) {
            // 版本号非纯数字，无法可靠比较 —— 保守视为超限，触发升级提示
            return true;
        }
    }

    // ---- 常量（默认值 = 当前已知可用；可被服务器下发覆盖）----
    private static volatile String appVersion = "2600034600";
    private static volatile String keyPrefix = "2cac4f2c6c3346a5b34e085725ef7e33migu";
    private static volatile String saltTail = "25";

    // ---- 算法模板（默认值 = 当前结构；可被服务器下发覆盖）----
    private static volatile String innerExpr = "md5(ts + pid + appVer[0:8])";
    private static volatile String outerExpr = "md5(inner + prefix + salt[0:4])";

    /** 当前生效的算法结构版本（与下发配置一致；未下发时为默认值）。 */
    private static volatile String currentVersion = "2";

    private static final SecureRandom RANDOM = new SecureRandom();

    private MiguSigner() {}

    /** 需升级 App 异常：服务端算法结构版本超出客户端可解析范围。 */
    public static final class NeedUpgradeException extends RuntimeException {
        public final String serverVersion;
        NeedUpgradeException(String serverVersion) {
            super("咪咕签名算法结构版本 " + serverVersion
                    + " 超出客户端支持范围（上限 " + MAX_SUPPORTED_VERSION + "），需升级 App");
            this.serverVersion = serverVersion;
        }
    }

    /**
     * 用服务器下发的完整配置更新签名常量与算法模板。
     *
     * <p>版本门控：下发 version > MAX_SUPPORTED_VERSION 时，**记录但不应用**，
     * 保持旧模板（{@link #sign} 会抛 NeedUpgradeException，绝不用未知模板硬算）。
     * 字段残缺时忽略该字段、保留原值（宁缺勿错：下发残缺配置不致签名全错）。
     * 线程安全：调用后所有 {@link #sign} 立即使用新值。
     *
     * @param version   算法结构版本号
     * @param inner     内层哈希表达式
     * @param outer     外层哈希表达式
     * @param appVersion 客户端版本号常量
     * @param keyPrefix  哈希固定前缀常量
     * @param saltTail   salt 固定后两位
     */
    public static synchronized void updateConfig(
            String version, String inner, String outer,
            String appVersion, String keyPrefix, String saltTail) {
        // 版本门控：超出支持范围则不应用模板（sign() 会据此抛 NeedUpgradeException）
        if (version != null && versionExceeds(version)) {
            currentVersion = version; // 记录服务端版本，供 sign() 判断
            return;
        }
        if (version != null && !version.isEmpty()) currentVersion = version;
        if (inner != null && !inner.isEmpty()) innerExpr = inner;
        if (outer != null && !outer.isEmpty()) outerExpr = outer;
        if (appVersion != null && !appVersion.isEmpty() && appVersion.length() >= 8) {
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
     * 计算签名（按当前下发的算法模板 + 常量）。
     *
     * @param timestampMs 毫秒时间戳（与请求里的 timestamp **必须是同一个值**，
     *                    否则上游算出来对不上，表现为 401/661/空地址）
     * @param pid         频道 pID
     * @param salt        本次请求的 salt（见 {@link #newSalt()}），必须与 URL 里的一致
     * @throws NeedUpgradeException 服务端算法结构版本超出客户端支持上限
     */
    public static String sign(long timestampMs, String pid, String salt) {
        // 版本门控：服务端版本超出支持范围，明确报错，不用旧模板硬算
        if (versionExceeds(currentVersion)) {
            throw new NeedUpgradeException(currentVersion);
        }
        // 模板解析可能抛 IllegalStateException（表达式畸形/未知变量/切片非法）——
        // 服务端下发了错误模板时，客户端无法计算，转为明确失败，不穿透为未分类崩溃。
        try {
            // 第一步：算内层
            String inner = evalHash(innerExpr,
                    "ts", String.valueOf(timestampMs),
                    "pid", pid == null ? "" : pid,
                    "salt", salt == null ? "" : salt);
            // 第二步：算外层（结果即 sign）
            return evalHash(outerExpr,
                    "ts", String.valueOf(timestampMs),
                    "pid", pid == null ? "" : pid,
                    "salt", salt == null ? "" : salt,
                    "inner", inner);
        } catch (IllegalStateException e) {
            // 模板不可解析：本客户端无法用当前下发的算法算签名，转为明确失败
            throw new NeedUpgradeException(currentVersion + "（模板解析失败: " + e.getMessage() + "）");
        }
    }

    /**
     * 解析并执行一个哈希表达式，如 {@code md5(ts + pid + appVer[0:8])}。
     *
     * <p>流程：① 去掉外层 {@code md5(...)}；② 按 {@code +} 拆项；③ 每项求值
     * （变量名 / 常量名 / 切片）；④ 拼接后取 md5。
     *
     * @param expr 哈希表达式
     * @param kv   变量值（ts/pid/salt/inner）
     */
    private static String evalHash(String expr, String... kv) {
        if (expr == null) return "";
        String e = expr.trim();
        // 去掉外层 md5(...)
        if (!e.startsWith("md5(") || !e.endsWith(")")) {
            throw new IllegalStateException("非法哈希表达式: " + expr);
        }
        String body = e.substring(4, e.length() - 1).trim();
        // 按 + 拆项（项内可能含 [start:end] 切片，不含 +）
        String[] terms = body.split("\\s*\\+\\s*");
        StringBuilder sb = new StringBuilder();
        for (String term : terms) {
            sb.append(evalTerm(term.trim(), kv));
        }
        return md5(sb.toString());
    }

    /**
     * 求一个项的值：变量名 / 常量名 / {@code name[start:end]} 切片。
     * 变量：ts/pid/salt/inner；常量：appVer（appVersion）/prefix（keyPrefix）。
     */
    private static String evalTerm(String term, String... kv) {
        // 切片形式 name[start:end]
        int lb = term.indexOf('[');
        if (lb >= 0) {
            String name = term.substring(0, lb).trim();
            int rb = term.indexOf(']', lb);
            if (rb < 0) throw new IllegalStateException("非法切片: " + term);
            String slice = term.substring(lb + 1, rb);
            String[] idx = slice.split(":");
            int start = idx.length > 0 ? parseIntSafe(idx[0], 0) : 0;
            int end = idx.length > 1 ? parseIntSafe(idx[1], 0) : 0;
            String full = resolveName(name, kv);
            int s = Math.max(0, Math.min(start, full.length()));
            int en = Math.max(s, Math.min(end, full.length()));
            return full.substring(s, en);
        }
        return resolveName(term, kv);
    }

    /** 解析变量/常量名，返回其字符串值。 */
    private static String resolveName(String name, String... kv) {
        // 变量名 → kv 中查找
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (kv[i].equals(name)) return kv[i + 1];
        }
        // 常量名映射
        if (name.equals("appVer")) return appVersion;
        if (name.equals("prefix")) return keyPrefix;
        throw new IllegalStateException("未知签名变量/常量: " + name);
    }

    private static int parseIntSafe(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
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
