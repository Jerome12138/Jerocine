package com.jerocine.player;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 「能否自动切源」判定（2026-12-14）。
 *
 * 用户两条口径：epid 不一致不自动切（不回退序号）、不要过于频繁地切。
 * 这里逐条锁住：
 * - epid 完全相等 → 可切
 * - 两侧都有 epid 但不等 → **不可切**（关键：不能回退去按集名/序号猜）
 * - 当前侧无 epid → 回退集名现算，且只有 EXACT 才可切
 * - 集名能对上但只是 SAME_PERIOD / POSITION 档 → 不可切
 */
public class AlignGateTest {

    private static final List<String> NONE = Collections.emptyList();

    @Test
    public void epid完全相等可自动切() {
        assertTrue(AlignGate.canAutoSwitch(
                1,
                Arrays.asList("p1|n=1", "p1|n=2", "p1|n=3"),
                Arrays.asList("剧 · 第1期", "剧 · 第2期", "剧 · 第3期"),
                Arrays.asList("p1|n=1", "p1|n=2", "p1|n=3"),
                Arrays.asList("剧 · 第1期", "剧 · 第2期", "剧 · 第3期")));
    }

    @Test
    public void 两侧都有epid但不等时不可切() {
        assertFalse("epid 不一致就不自动切，不能回退按序号猜", AlignGate.canAutoSwitch(
                1,
                Arrays.asList("p1|n=1", "p1|n=2"),
                Arrays.asList("第1期", "第2期"),
                Arrays.asList("p1|n=1", "p1|n=9"),
                Arrays.asList("第1期", "第2期")));
    }

    @Test
    public void 当前侧无epid时回退集名现算且只认EXACT() {
        // 集名完全相同 → EXACT → 可切
        assertTrue(AlignGate.canAutoSwitch(
                0,
                Arrays.asList("", ""),
                Arrays.asList("剧 · 第1期", "剧 · 第2期"),
                Arrays.asList("p1|n=1", "p1|n=2"),
                Arrays.asList("剧 · 第1期", "剧 · 第2期")));
    }

    @Test
    public void 集名只到位置档时不可切() {
        // 完全不同的命名体系，align 只能给 POSITION（按位置兜底）→ 不放行
        assertFalse(AlignGate.canAutoSwitch(
                0,
                NONE,
                Arrays.asList("甲", "乙", "丙"),
                NONE,
                Arrays.asList("完全不同的名字A", "完全不同的名字B", "完全不同的名字C")));
    }

    @Test
    public void 目标侧epid整列为空时回退集名现算() {
        assertTrue(AlignGate.canAutoSwitch(
                0,
                Arrays.asList("p1|n=1"),
                Arrays.asList("第1期"),
                Arrays.asList("", ""),
                Arrays.asList("第1期", "第2期")));
    }

    @Test
    public void 集下标越界或负数不可切() {
        assertFalse(AlignGate.canAutoSwitch(
                -1, NONE, NONE, NONE, NONE));
        assertFalse("下标超出 epid 列时 epid 视为空，仍走回退；集名列也空则不可切",
                AlignGate.canAutoSwitch(5, Arrays.asList("p1|n=1"), Arrays.asList("第1期"), NONE, NONE));
    }
}