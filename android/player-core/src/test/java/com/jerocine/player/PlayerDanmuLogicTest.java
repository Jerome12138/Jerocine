package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Map;

import master.flame.danmaku.danmaku.model.BaseDanmaku;

/**
 * 弹幕纯逻辑单测（2026-12-25 M1）—— mode 映射 / 池键 / 聚合接口 query 构造。
 * 口径对齐 web 端 useDanmaku / utils/danmu（见 Harness docs/07-弹幕 调研文档）。
 */
public class PlayerDanmuLogicTest {

    // ============================ dfmTypeOf ============================

    @Test
    public void dfmTypeOf_scrollModes() {
        assertEquals(BaseDanmaku.TYPE_SCROLL_RL, PlayerDanmuLogic.dfmTypeOf(1));
        assertEquals(BaseDanmaku.TYPE_SCROLL_LR, PlayerDanmuLogic.dfmTypeOf(2));
        // 3/未知档: web 侧 1/2/3 都归滚动, 安卓同口径 → 默认滚动(RL)
        assertEquals(BaseDanmaku.TYPE_SCROLL_RL, PlayerDanmuLogic.dfmTypeOf(3));
        assertEquals(BaseDanmaku.TYPE_SCROLL_RL, PlayerDanmuLogic.dfmTypeOf(0));
        assertEquals(BaseDanmaku.TYPE_SCROLL_RL, PlayerDanmuLogic.dfmTypeOf(99));
    }

    @Test
    public void dfmTypeOf_topBottomModes() {
        assertEquals(BaseDanmaku.TYPE_FIX_BOTTOM, PlayerDanmuLogic.dfmTypeOf(4));
        assertEquals(BaseDanmaku.TYPE_FIX_TOP, PlayerDanmuLogic.dfmTypeOf(5));
    }

    // ============================ poolKey ============================

    @Test
    public void poolKey_epidPreferred_crossSourceShares() {
        // 同 epid(跨源同集) → 同键, 切源不重拉
        String a = PlayerDanmuLogic.poolKey("155858", "s=-|v=-|n=3", 0, 2);
        String b = PlayerDanmuLogic.poolKey("155858", "s=-|v=-|n=3", 7, 2);
        assertEquals(a, b);
    }

    @Test
    public void poolKey_emptyEpidFallsBackToSourceIndex() {
        // epid 缺失 → 片+源+集, 不同源不同键(不误共享)
        String a = PlayerDanmuLogic.poolKey("155858", "", 0, 2);
        String b = PlayerDanmuLogic.poolKey("155858", "", 1, 2);
        assertFalse(a.equals(b));
        assertTrue(a.startsWith("155858|i|"));
    }

    @Test
    public void poolKey_nullEpidSameAsEmpty() {
        assertEquals(PlayerDanmuLogic.poolKey("m", null, 0, 1),
                PlayerDanmuLogic.poolKey("m", "", 0, 1));
    }

    // ============================ query ============================

    @Test
    public void query_episodeIsOneBased() {
        // web 传 currentEpisodeIndex + 1, 安卓同口径
        Map<String, String> q = PlayerDanmuLogic.query("现在就出发第4季", 0, 2026, "", "", 0, "");
        assertEquals("1", q.get("episode"));
        assertEquals("3", PlayerDanmuLogic.query("x", 2, 0, "", "", 0, "").get("episode"));
    }

    @Test
    public void query_emptyValuesOmitted() {
        Map<String, String> q = PlayerDanmuLogic.query("  片名  ", 0, 0, "", "", 0, "");
        assertEquals(2, q.size());
        assertEquals("片名", q.get("title")); // trim
        assertEquals(null, q.get("year"));  // year<=0 不传
        assertEquals(null, q.get("epid"));
        assertEquals(null, q.get("epTitle"));
        assertEquals(null, q.get("epNum"));  // M2: epNum<=0 / epk 空串不传（宁缺勿错）
        assertEquals(null, q.get("epk"));
    }

    @Test
    public void query_fullParams() {
        Map<String, String> q = PlayerDanmuLogic.query("片名", 5, 2026,
                "s=-|v=-|p=-|n=6", "20261112第6期",
                6, "v1|d=20261112|n=6|e=0|p=-|v=|vn=0|s=|o=0|from=bridge");
        assertEquals("片名", q.get("title"));
        assertEquals("6", q.get("episode"));
        assertEquals("2026", q.get("year"));
        assertEquals("s=-|v=-|p=-|n=6", q.get("epid"));
        assertEquals("20261112第6期", q.get("epTitle"));
        assertEquals("6", q.get("epNum"));
        assertEquals("v1|d=20261112|n=6|e=0|p=-|v=|vn=0|s=|o=0|from=bridge", q.get("epk"));
    }

    @Test
    public void query_emptyTitleStillSendsEpisode() {
        // title 缺失时本不该发请求(helper 守卫), 但 query 自身仍保持 episode 语义完整
        Map<String, String> q = PlayerDanmuLogic.query("", 1, 0, null, null, 0, null);
        assertEquals("2", q.get("episode"));
        assertEquals(1, q.size());
    }

    // ============================ 集身份派生（M2） ============================

    @Test
    public void deriveIdentity_emptyPoolIsNone() {
        // 触发但无自带期号 + 无池 → NONE（没池可借, 宁缺勿错）
        assertEquals(0, PlayerDanmuLogic.deriveIdentity("20260803上", null).epNum);
        assertEquals("", PlayerDanmuLogic.deriveIdentity("20260803上", new String[0]).epk);
        // 自带期号不受空池影响（2026-12-25 复核: 主线程免收池的前提）—— 第N集直发 self
        PlayerDanmuLogic.Identity self = PlayerDanmuLogic.deriveIdentity("第3集", new String[0]);
        assertEquals(3, self.epNum);
        assertTrue(self.epk.endsWith("from=self"));
    }

    @Test
    public void deriveIdentity_untriggeredTitleIsEmpty() {
        // 无日期/主次/变体/栏目/期号的裸集名不触发（与 web episodeTriggered 同口径）
        PlayerDanmuLogic.Identity id = PlayerDanmuLogic.deriveIdentity("正片", new String[]{"20260803上"});
        assertEquals(0, id.epNum);
        assertEquals("", id.epk);
    }

    @Test
    public void deriveIdentity_selfNumAndBridgeAndAnchor() {
        // 自带期号 → self, num 直接用
        PlayerDanmuLogic.Identity self = PlayerDanmuLogic.deriveIdentity(
                "第3期20260803", new String[]{"第3期20260803", "20260803上"});
        assertEquals(3, self.epNum);
        assertTrue(self.epk.endsWith("from=self"));
        assertTrue(self.epk.startsWith("v1|d=20260803|n=3"));

        // 无期号经他源桥接 → bridge, epk 的 n 段覆盖为桥接值
        PlayerDanmuLogic.Identity bridge = PlayerDanmuLogic.deriveIdentity(
                "20260803上", new String[]{"第3期20260803上"});
        assertEquals(3, bridge.epNum);
        assertEquals("v1|d=20260803|n=3|e=0|p=上|v=|vn=0|s=|o=0|from=bridge", bridge.epk);

        // 无源可借 → 锚点兑底（同 web XD9 黄金口径, 详见 EpisodeKeyTest）
        PlayerDanmuLogic.Identity anchor = PlayerDanmuLogic.deriveIdentity(
                "20260810上", new String[]{"20260803上", "20260803中", "20260804下",
                        "20260810上", "20260810中", "20260811下"});
        assertEquals(2, anchor.epNum);
        assertTrue(anchor.epk.endsWith("from=anchor"));
    }

    @Test
    public void liteTier_reducesDanmuDensityAndSamplingCap() {
        // 低配 LITE(2026-12-25): 同屏条数上限与采样上限均降一档
        assertEquals(18, PlayerDanmuLogic.scrollMaxLines(false));
        assertEquals(10, PlayerDanmuLogic.scrollMaxLines(true));
        assertEquals(6, PlayerDanmuLogic.fixMaxLines(false));
        assertEquals(3, PlayerDanmuLogic.fixMaxLines(true));
        assertEquals(12000, PlayerDanmuLogic.sampleCap(false));
        assertEquals(6000, PlayerDanmuLogic.sampleCap(true));
    }
}
