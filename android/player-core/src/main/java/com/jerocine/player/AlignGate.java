package com.jerocine.player;

import java.util.List;

/**
 * 「这个源能不能**自动**切过去」的判定（2026-12-14）。
 *
 * 用户口径（两条，必须同时满足）：
 * 1. **epid 不一致不要自动切** —— 也不回退到序号/位置逻辑，否则切过去的是「另一个第 N 集」，
 *    内容对不上，比卡顿更糟；
 * 2. 自动切源不要过于频繁，明明当前不卡也切 —— 所以判定要严，宁可不切。
 *
 * 为什么单独抽成纯函数：
 * - 原来的判定在 `PlayerActivity.alignableOnly()` 里，直接抓 `session.sourceList` 并现算集名，
 *   既难测、又把正则归一化压在主线程（这台投影仪 API 23 / 30MB 堆上实测 ANR）；
 * - 抽出来之后是纯输入输出，可以单测覆盖「epid 相等 / 不等 / 缺数据」三类边界。
 *
 * 判定顺序（重要）：
 * ① `curEpid` 非空且目标侧**有** epid 数据 → **严格字符串比较**：相等才可切，不等直接否。
 *    这一步连集名解析都不需要，是 O(1) 的，顺带把主线程开销降到最低。
 * ② 否则（当前侧无 epid，或目标侧整列为空/老载荷）→ 回退「集名现算」的 EXACT 档
 *    （{@link EpisodeAlign} 的①档：身份串相容 + 同集的证据层校验）。
 *    这是**唯一**的回退，且只接受 EXACT —— SAME_PERIOD / SAME_DATE / BY_SERIES /
 *    BY_ORDINAL / POSITION 全部不放行。
 */
public final class AlignGate {

    private AlignGate() {
    }

    /**
     * @param curEp     当前播放的集下标（对应 {@code epids}/{@code titles}）
     * @param curEpids  当前源的服务端 epid 列（与 titles 一一对应，可为空串）
     * @param curTitles 当前源的集名（展示用拼接串，回退路径要用）
     * @param tgtEpids  目标源的 epid 列
     * @param tgtTitles 目标源的集名
     * @return true = 可以自动切过去
     */
    public static boolean canAutoSwitch(
            int curEp,
            List<String> curEpids, List<String> curTitles,
            List<String> tgtEpids, List<String> tgtTitles) {
        if (curEp < 0) return false;

        String curEpid = epidAt(curEpids, curEp);
        if (!curEpid.isEmpty() && hasAnyEpid(tgtEpids)) {
            // ① 严格 epid 相等：只认完全一致的那一集
            for (int i = 0; i < sizeOf(tgtEpids); i++) {
                if (curEpid.equals(epidAt(tgtEpids, i))) return true;
            }
            // 目标侧有 epid 数据但对不上 → 明确「epid 不一致」，不自动切（不回退）
            return false;
        }

        // ② 缺 epid 数据才回退集名现算，且只接受 EXACT
        if (curTitles == null || tgtTitles == null) return false;
        return EpisodeAlign.align(curEp, curTitles, tgtTitles).tier == EpisodeAlign.Tier.EXACT;
    }

    private static int sizeOf(List<String> list) {
        return list == null ? 0 : list.size();
    }

    private static String epidAt(List<String> epids, int index) {
        if (epids == null || index < 0 || index >= epids.size()) return "";
        String v = epids.get(index);
        return v == null ? "" : v.trim();
    }

    private static boolean hasAnyEpid(List<String> epids) {
        if (epids == null) return false;
        for (String e : epids) {
            if (e != null && !e.trim().isEmpty()) return true;
        }
        return false;
    }
}