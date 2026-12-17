package com.jerocine.player;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * 咪咕 playurl 请求头守卫（源码级）。
 *
 * <p>背景（2026-12-17 实测）：上游把「旧版 AppVersion + {@code appCode: miguvideo_default_android}」
 * 判为黑名单，回 {@code 401 BLACK_APP_OR_TERMINAL}；去掉 {@code appCode} 头后旧签名与 720P
 * 链路原样恢复（主清单/变体/分片全 200）。这个头在 2026-12-04 ~ 12-15 期间曾是"必需四头"
 * 之一，极易被误加回来，所以用源码守卫钉死两处请求构造：
 * <ul>
 *   <li>两个 Activity 的 playurl 请求都<b>不得</b>出现 {@code .header("appCode", ...)}；</li>
 *   <li>必需的 android 头（AppVersion / TerminalId / X-UP-CLIENT-CHANNEL-ID / ClientId）
 *       仍都在，防误删。</li>
 * </ul>
 */
public final class MiguRequestHeaderGuardTest {

    /** 参与 playurl 请求构造的两个壳（直播壳 / 播放器壳）。 */
    private static final String[] TARGETS = {
            "player-core/src/main/java/com/jerocine/player/LivePlayerActivity.java",
            "player-core/src/main/java/com/jerocine/player/PlayerActivity.java",
    };

    /** 必须保留的头（少一个就 401 或只给 540P）。 */
    private static final String[] REQUIRED_HEADERS = {
            ".header(\"AppVersion\"",
            ".header(\"TerminalId\"",
            ".header(\"X-UP-CLIENT-CHANNEL-ID\"",
            ".header(\"ClientId\"",
    };

    @Test
    public void playurlRequestMustNotSendAppCodeHeader() throws IOException {
        File root = resolveAndroidRoot();
        assertNotNull("找不到 android 根目录（settings.gradle）", root);
        for (String rel : TARGETS) {
            File f = new File(root, rel);
            assertTrue("缺少文件: " + rel, f.isFile());
            String src = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            assertFalse(rel + " 不应再带 appCode 请求头（2026-12-17：带上即 BLACK_APP_OR_TERMINAL）",
                    src.contains(".header(\"appCode\""));
        }
    }

    @Test
    public void playurlRequestKeepsRequiredAndroidHeaders() throws IOException {
        File root = resolveAndroidRoot();
        assertNotNull("找不到 android 根目录（settings.gradle）", root);
        for (String rel : TARGETS) {
            File f = new File(root, rel);
            assertTrue("缺少文件: " + rel, f.isFile());
            String src = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            for (String h : REQUIRED_HEADERS) {
                if (!src.contains(h)) {
                    fail(rel + " 缺少必需请求头片段: " + h);
                }
            }
        }
    }

    private static File resolveAndroidRoot() {
        File dir = new File(System.getProperty("user.dir", ".")).getAbsoluteFile();
        for (int depth = 0; dir != null && depth < 6; depth++) {
            if (new File(dir, "settings.gradle").isFile()
                    && new File(dir, "player-core").isDirectory()) {
                return dir;
            }
            dir = dir.getParentFile();
        }
        return null;
    }
}
