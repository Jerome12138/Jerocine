package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** 源测速结果里的分辨率取舍（2026-12-25）：两跳 master 取像素更多的那个。 */
public class SourceProbeHelperResolutionTest {

    @Test
    public void higherResolution_picksMorePixels() {
        assertEquals("1920x1080", SourceProbeHelper.higherResolution("1280x720", "1920x1080"));
        assertEquals("1920x1080", SourceProbeHelper.higherResolution("1920x1080", "1280x720"));
        // 空/非法 → 取有效那个
        assertEquals("1280x720", SourceProbeHelper.higherResolution("", "1280x720"));
        assertEquals("1280x720", SourceProbeHelper.higherResolution("bad", "1280x720"));
        assertEquals("", SourceProbeHelper.higherResolution("", ""));
        // 并列保留 a（确定性）
        assertEquals("1280x720", SourceProbeHelper.higherResolution("1280x720", "1280x720"));
        assertEquals(1920 * 1080L, SourceProbeHelper.resolutionPixels("1920x1080"));
        assertEquals(0L, SourceProbeHelper.resolutionPixels("bad"));
    }

    /** 「每次测速用的是当前集」（2026-12-25 用户确认口径）：probeOne 必须走
     *  switchSourceAligned(currentEpisode, curTitles → 目标源 titles) 取将播集下标, 不能裸用 currentEpisode。 */
    @Test
    public void probeOne_usesSwitchSourceAlignedOnCurrentEpisode() throws Exception {
        String s = new String(Files.readAllBytes(
                new File("src/main/java/com/jerocine/player/SourceProbeHelper.java").toPath()),
                StandardCharsets.UTF_8);
        int i = s.indexOf("private static SourceSpeedRanker.Result probeOne(");
        assertTrue(i >= 0);
        String body = s.substring(i, s.indexOf("private static byte[] httpGet", i));
        assertTrue("probeOne 必须 switchSourceAligned 对齐当前集",
                body.contains("PlaybackTarget.switchSourceAligned("));
        assertTrue(body.contains("currentEpisode"));
    }
}
