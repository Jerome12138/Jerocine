package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

/**
 * 方案 C 形态 1：本地签名 + 算法模板/常量下发 + 版本门控。
 * 锁：① 默认模板+常量算出的签名命中黄金样本；② applyConfig 能更新模板与常量；
 * ③ 版本超出上限时 sign 抛 NeedUpgradeException；④ 加载器门控不误触发。
 *
 * <p>注：加载器的 HTTP+JSON 解析薄层依赖 Android 运行时的 org.json，单测环境是 stub，
 * 故配置应用与签名逻辑走 {@link MiguSignConfigLoader#applyConfig} / {@link MiguSigner} 验证。
 */
public class MiguSignConfigTest {

    private static final long GOLD_TS = 1797504451686L;
    private static final String GOLD_PID = "651632648";
    private static final String GOLD_SALT = "00853425";
    private static final String GOLD_SIGN = "466609984e2b104384caeead5a7bbeb9";

    @After
    public void reset() {
        // 还原默认模板与常量，避免用例间串扰
        MiguSigner.updateConfig("2",
                "md5(ts + pid + appVer[0:8])", "md5(inner + prefix + salt[0:4])",
                "2600034600", "2cac4f2c6c3346a5b34e085725ef7e33migu", "25");
    }

    /** 默认模板 + 默认常量算出的签名，必须命中黄金样本。 */
    @Test
    public void default_signMatchesGolden() {
        assertEquals(GOLD_SIGN, MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT));
    }

    /** applyConfig 更新常量后，签名随之变化（证明常量确实参与计算）。 */
    @Test
    public void applyConfig_changesSign() {
        String before = MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT);
        MiguSignConfigLoader.applyConfig("2",
                "md5(ts + pid + appVer[0:8])", "md5(inner + prefix + salt[0:4])",
                "2600034600", "NEW_PREFIX_abc", "25");
        assertNotEquals("改 keyPrefix 后签名应变化", before,
                MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT));
    }

    /** 残缺字段（null/空）忽略，保留原值，不破坏签名。 */
    @Test
    public void applyConfig_nullOrEmptyIgnored() {
        MiguSignConfigLoader.applyConfig("2", null, "", null, "", null);
        assertEquals(GOLD_SIGN, MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT));
    }

    /** 版本门控：服务端版本超出客户端支持上限，sign 抛 NeedUpgradeException。 */
    @Test
    public void versionGate_throwsWhenExceeds() {
        // 下发一个超出上限的版本（模拟服务端算法结构大改）
        MiguSignConfigLoader.applyConfig("99",
                "md5(ts + pid + appVer[0:8])", "md5(inner + prefix + salt[0:4])",
                "2600034600", "2cac4f2c6c3346a5b34e085725ef7e33migu", "25");
        MiguSigner.NeedUpgradeException e = assertThrows(MiguSigner.NeedUpgradeException.class,
                () -> MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT));
        assertEquals("99", e.serverVersion);
    }

    /** 版本号 ≥10 的多位数边界：字符串比较会漏，数字比较必须捕获。 */
    @Test
    public void versionGate_multiDigitBoundary() {
        // "10" 用字符串比较 "10".compareTo("2") < 0 会漏，数字比较必须触发
        MiguSignConfigLoader.applyConfig("10",
                "md5(ts + pid + appVer[0:8])", "md5(inner + prefix + salt[0:4])",
                "2600034600", "2cac4f2c6c3346a5b34e085725ef7e33migu", "25");
        assertThrows(MiguSigner.NeedUpgradeException.class,
                () -> MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT));
    }

    /** 版本号非纯数字时，保守视为超限，触发升级提示。 */
    @Test
    public void versionGate_nonNumericConservative() {
        MiguSignConfigLoader.applyConfig("v2-beta",
                "md5(ts + pid + appVer[0:8])", "md5(inner + prefix + salt[0:4])",
                "2600034600", "2cac4f2c6c3346a5b34e085725ef7e33migu", "25");
        assertThrows(MiguSigner.NeedUpgradeException.class,
                () -> MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT));
    }

    /** 模板畸形（未知变量）时，解析失败转 NeedUpgradeException，不抛未分类 IllegalStateException。 */
    @Test
    public void template_malformedThrowsUpgradeNotCrash() {
        // 下发一个含未知变量的非法模板
        MiguSignConfigLoader.applyConfig("2",
                "md5(ts + pid + unknownVar[0:8])", "md5(inner + prefix + salt[0:4])",
                "2600034600", "2cac4f2c6c3346a5b34e085725ef7e33migu", "25");
        // 必须是 NeedUpgradeException（可分类），而非 IllegalStateException（未分类崩溃）
        assertThrows(MiguSigner.NeedUpgradeException.class,
                () -> MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT));
    }

    /** 版本在支持范围内时正常签名。 */
    @Test
    public void versionGate_withinRangeWorks() {
        MiguSignConfigLoader.applyConfig("2",
                "md5(ts + pid + appVer[0:8])", "md5(inner + prefix + salt[0:4])",
                "2600034600", "2cac4f2c6c3346a5b34e085725ef7e33migu", "25");
        assertEquals(GOLD_SIGN, MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT));
    }

    /** 算法模板改变（切片下标）后，签名随之变化（证明模板确实驱动计算）。 */
    @Test
    public void template_changesSign() {
        String before = MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT);
        // 改内层切片：appVer[0:8] → appVer[0:10]（取更多位）
        MiguSignConfigLoader.applyConfig("2",
                "md5(ts + pid + appVer[0:10])", "md5(inner + prefix + salt[0:4])",
                "2600034600", "2cac4f2c6c3346a5b34e085725ef7e33migu", "25");
        assertNotEquals("改模板后签名应变化", before,
                MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT));
    }

    /** 加载器门控：空 apiBase 不触发。 */
    @Test
    public void loader_emptyApiBaseNoop() {
        MiguSignConfigLoader.fetchAsync("", (url) -> "{}");
        // 无异常即通过（不拉取、不应用）
    }

    /** 加载器门控：null fetcher 不触发。 */
    @Test
    public void loader_nullFetcherNoop() {
        MiguSignConfigLoader.fetchAsync("https://x.test", null);
        // 无异常即通过
    }
}
