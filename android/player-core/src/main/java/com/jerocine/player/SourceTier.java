package com.jerocine.player;

/**
 * 采集源质量档位（2026-12-25）—— 服务端按近 30 天播放侧测速 P90 + 主要分辨率评定，
 * 随 {@code /films/{mid}/play} 的 {@code sources[].tier} 下发。
 *
 * <p>取值：{@link #PREFERRED} 优选 / {@code normal} 普通 / {@code poor} 较差 / 空（未评：样本不足）。
 * 端侧消费口径（用户 2026-12-25 定）：
 * <ul>
 *   <li><b>自动切源只在优选源</b>：{@link PlayerActivity#alignableIn} 候选先过本类判优；</li>
 *   <li><b>优选源永远显示在前面</b>：{@link SourceDisplayOrder} 排序首选键。</li>
 * </ul>
 */
public final class SourceTier {

    /** 优选（服务端评定）。 */
    public static final String PREFERRED = "preferred";

    private SourceTier() {}

    /** 是否优选源（tier == "preferred"）。空/空串/其它一律 false（未评不当作优选）。 */
    public static boolean isPreferred(String tier) {
        return PREFERRED.equals(tier);
    }
}
