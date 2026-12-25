package com.jerocine.player;

import java.util.LinkedHashMap;
import java.util.Map;

import master.flame.danmaku.danmaku.model.BaseDanmaku;

/**
 * 弹幕纯逻辑（2026-12-25 M1）—— 池键 / 聚合接口 query 参数 / dandanplay mode→DFM 类型映射.
 *
 * <p>口径对齐 web 端 {@code useDanmaku.ts} / {@code utils/danmu.ts}：
 * <ul>
 *   <li>池键 = 片 + epid（跨源同集复用一次拉取，切源不重拉）；epid 缺失时退化为 片+源+集；</li>
 *   <li>query 只传实测值（宁缺勿错）：epid/epTitle/year 空值一律不传，服务端走既有回退链；</li>
 *   <li>episode = 集下标 + 1（1-based，web 同口径 {@code currentEpisodeIndex + 1}）；</li>
 *   <li>mode 1/2/3 = 滚动、4 = 底部、5 = 顶部（未知档按滚动处理）。</li>
 * </ul>
 */
public final class PlayerDanmuLogic {

    private PlayerDanmuLogic() {}

    /** 集身份派生结果（M2）: epNum 仅 &gt;0 才传参; epk 仅非空才传（触发集必有）。 */
    public static final class Identity {
        public final int epNum;
        public final String epk;

        public Identity(int epNum, String epk) {
            this.epNum = epNum;
            this.epk = epk;
        }
    }

    /** 无全量集名池时的派生结果（桥接/锚点都需要全片集名池, 没有就不猜）。 */
    public static final Identity IDENTITY_NONE = new Identity(0, "");

    /**
     * 集身份派生（M2, 口径 = web useDanmaku）:
     * {@code epNum = derivedNumFor(title, all)}（A2: 自带→桥接→锚点）,
     * {@code epk = epKeyString(title, epNum, 0, 期号来源)} —— 触发的集都发（from 标注来源）,
     * 未触发返回空 epk。
     */
    public static Identity deriveIdentity(String title, String[] allTitles) {
        com.jerocine.shell.epid.EpisodeKey k = com.jerocine.shell.epid.EpisodeKey.parse(title);
        if (!k.triggered()) return IDENTITY_NONE;
        // 自带期号: 直接 self，**不需要全量集名池**（2026-12-25 复核: 剧集绝大多数是「第N集」,
        // 帮主线程免收池/后台免 parse 池; 此前空池早返回会把这类集误判成 NONE）
        if (k.num > 0) {
            return new Identity(k.num,
                    com.jerocine.shell.epid.EpisodeKey.epKeyString(title, k.num, 0, "self"));
        }
        if (allTitles == null || allTitles.length == 0) return IDENTITY_NONE;
        int num = com.jerocine.shell.epid.EpisodeKey.derivedNumFor(title, allTitles);
        String from = com.jerocine.shell.epid.EpisodeKey.derivedNumSourceFor(title, allTitles);
        String epk = com.jerocine.shell.epid.EpisodeKey.epKeyString(title, num, 0, from);
        return new Identity(num, epk);
    }

    /** dandanplay mode → DFM 弹幕类型. */
    public static int dfmTypeOf(int danmuMode) {
        switch (danmuMode) {
            case 2: return BaseDanmaku.TYPE_SCROLL_LR;
            case 4: return BaseDanmaku.TYPE_FIX_BOTTOM;
            case 5: return BaseDanmaku.TYPE_FIX_TOP;
            default: return BaseDanmaku.TYPE_SCROLL_RL;
        }
    }

    /** 弹幕池键：同 epid（跨源同集）复用一次拉取；epid 缺失时退化为 片+源+集. */
    public static String poolKey(String filmId, String epid, int sourceIndex, int epIndex) {
        if (epid != null && !epid.isEmpty()) return filmId + "|e|" + epid;
        return filmId + "|i|" + sourceIndex + "|" + epIndex;
    }

    /** GET /danmu/aggregate 的 query 参数（M2 加 epNum/epk; {@code epTitle} 用裸集名; 只传实测值, 空值不传）. */
    public static Map<String, String> query(String title, int epIndex, int year,
                                            String epid, String epTitle, int epNum, String epk) {
        LinkedHashMap<String, String> q = new LinkedHashMap<>();
        if (title != null && !title.trim().isEmpty()) q.put("title", title.trim());
        q.put("episode", String.valueOf(epIndex + 1));
        if (year > 0) q.put("year", String.valueOf(year));
        if (epid != null && !epid.isEmpty()) q.put("epid", epid);
        if (epTitle != null && !epTitle.isEmpty()) q.put("epTitle", epTitle);
        if (epNum > 0) q.put("epNum", String.valueOf(epNum));
        if (epk != null && !epk.isEmpty()) q.put("epk", epk);
        return q;
    }

    // ==================== 低配(LITE)档取舍（2026-12-25, 复用 VisualTier） ====================

    /** 滚动弹幕同屏上限: LITE 降密度 10 行(软渲染逐帧画几千字很吃 CPU) / FULL 18 行。 */
    public static int scrollMaxLines(boolean lite) {
        return lite ? 10 : 18;
    }

    /** 顶部/底部固定弹幕同屏上限: LITE 3 条 / FULL 6 条。 */
    public static int fixMaxLines(boolean lite) {
        return lite ? 3 : 6;
    }

    /** 超大集采样上限: LITE 6000 条(降对象图/内存峰值) / FULL 12000 条。 */
    public static int sampleCap(boolean lite) {
        return lite ? 6000 : 12000;
    }
}
