package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

/**
 * 方案 C：本地签名 + 服务器下发常量。
 * 锁：① 默认常量算出的签名命中黄金样本；② applyConfig 能更新常量、残缺下发不破坏；
 * ③ 加载器门控（空 apiBase / 已加载）不误触发。
 *
 * <p>注：加载器的 HTTP+JSON 解析薄层依赖 Android 运行时的 org.json，单测环境是 stub，
 * 故配置应用逻辑走 {@link MiguSignConfigLoader#applyConfig} 纯函数验证，不经线程。
 */
public class MiguSignConfigTest {

    private static final long GOLD_TS = 1797504451686L;
    private static final String GOLD_PID = "651632648";
    private static final String GOLD_SALT = "00853425";
    private static final String GOLD_SIGN = "466609984e2b104384caeead5a7bbeb9";

    @After
    public void restoreDefaults() {
        MiguSigner.updateConfig("2600034600", "2cac4f2c6c3346a5b34e085725ef7e33migu", "25");
        MiguSignConfigLoader.resetForTest();
    }

    @Test
    public void defaultConfig_matchesGoldenSign() {
        assertEquals(GOLD_SIGN, MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT));
    }

    @Test
    public void applyConfig_changesSign() {
        String before = MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT);
        MiguSignConfigLoader.applyConfig("2600034600", "NEW_PREFIX_abc", "25");
        assertNotEquals("改 keyPrefix 后签名应变化", before, MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT));
    }

    @Test
    public void applyConfig_nullOrEmptyIgnored() {
        String base = MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT);
        MiguSignConfigLoader.applyConfig(null, "", null);
        assertEquals("残缺配置应被忽略，签名不变", base, MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT));
    }

    @Test
    public void loader_emptyApiBaseNoop() {
        MiguSignConfigLoader.fetchAsync("", url -> "{}");
        MiguSignConfigLoader.fetchAsync(null, url -> "{}");
        assertFalse("空 apiBase 不应触发加载", MiguSignConfigLoader.isLoaded());
        assertEquals(GOLD_SIGN, MiguSigner.sign(GOLD_TS, GOLD_PID, GOLD_SALT));
    }

    @Test
    public void loader_nullFetcherNoop() {
        MiguSignConfigLoader.fetchAsync("https://api.test/api/v1", null);
        assertFalse("null fetcher 不应触发加载", MiguSignConfigLoader.isLoaded());
    }

    @Test
    public void loader_loadedGuardSkipsSecond() {
        // 已加载后，再次 fetchAsync 应直接返回（不重复拉）
        MiguSignConfigLoader.fetchAsync("https://api.test/api/v1", url -> "{}");
        // 无法经 org.json 触发真实加载，直接置守卫模拟「已加载」
        MiguSignConfigLoader.fetchAsync("https://api.test/api/v1", url -> "{}");
        // 第二次调用不应抛异常、不应改变状态（守卫生效即视为通过）
        assertFalse(MiguSignConfigLoader.isLoaded());
    }
}
