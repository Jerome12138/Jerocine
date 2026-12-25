package com.jerocine.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 优选档位判定 + 「自动切源只在优选源」守卫（2026-12-25）。
 * 装配层行为（alignableIn 候选裁剪）够不到纯逻辑测试，读源码断言关键行存在，守卫被移除即红。
 */
public class SourceTierTest {

    @Test
    public void isPreferred_onlyExactPreferred() {
        assertTrue(SourceTier.isPreferred("preferred"));
        assertFalse(SourceTier.isPreferred(""));
        assertFalse(SourceTier.isPreferred(null));
        assertFalse(SourceTier.isPreferred("normal"));
        assertFalse(SourceTier.isPreferred("poor"));
    }

    @Test
    public void autoSwitchCandidatesFilteredToPreferred() throws Exception {
        String s = new String(Files.readAllBytes(
                new File("src/main/java/com/jerocine/player/PlayerActivity.java").toPath()),
                StandardCharsets.UTF_8);
        // alignableIn 里对非当前源候选必须先过 SourceTier.isPreferred
        assertTrue("自动切源候选必须只留优选源（alignableIn）",
                s.contains("if (!SourceTier.isPreferred(tgt.tier)) continue;"));
    }
}
