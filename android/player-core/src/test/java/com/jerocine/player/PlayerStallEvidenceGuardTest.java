package com.jerocine.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 自动切源「卡顿证据」时机守卫（2026-12-25）—— 装配层行为读源码断言：
 * 证据（lastStallDetectedAt）只能在越线（onStallFire）记录，不能在一进缓冲（armStallWatchdog）就记，
 * 否则 1-2s 的正常缓冲会点亮 120s 证据窗口 → 探针完成就「播得好好的也主动切源」。
 */
public class PlayerStallEvidenceGuardTest {

    /** 取 methodBody：从签名行起、到下一个成员起始为止（与弹幕守卫用例同一实现）。 */
    private static String methodBody(String all, String signature) throws Exception {
        String src = new String(Files.readAllBytes(
                new File("src/main/java/com/jerocine/player/PlayerActivity.java").toPath()),
                StandardCharsets.UTF_8);
        int start = src.indexOf(signature);
        assertTrue("找不到方法: " + signature, start >= 0);
        int end = src.length();
        String[] markers = {"\n    /**", "\n    @Override", "\n    private ", "\n    public ",
                "\n    protected ", "\n    static "};
        for (String m : markers) {
            int i = src.indexOf(m, start + signature.length());
            if (i >= 0 && i < end) end = i;
        }
        return src.substring(start, end);
    }

    private static String src(String rel) throws Exception {
        File f = new File(rel);
        assertTrue("源码文件不存在: " + rel, f.isFile());
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void armStallWatchdog_doesNotRecordEvidence() throws Exception {
        String body = methodBody(src("src/main/java/com/jerocine/player/PlayerActivity.java"),
                "private void armStallWatchdog");
        assertFalse("一进缓冲不得记卡顿证据（会点亮 120s 主动切源窗口）",
                body.contains("lastStallDetectedAt ="));
    }

    @Test
    public void onStallFire_recordsEvidenceOnThresholdCross() throws Exception {
        String body = methodBody(src("src/main/java/com/jerocine/player/PlayerActivity.java"),
                "private void onStallFire");
        assertTrue("越线(12s)时必须记卡顿证据",
                body.contains("lastStallDetectedAt = stallSince"));
    }
}
