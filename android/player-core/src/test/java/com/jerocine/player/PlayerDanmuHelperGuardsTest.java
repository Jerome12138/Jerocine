package com.jerocine.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 弹幕装配层守卫（2026-12-25 审查）—— 「换片重建 helper / 关开关不拉取 / 切集回调门槛」
 * 都是装配层行为，纯逻辑用例够不到：读源码断言关键行存在，守卫被移除即红。
 */
public class PlayerDanmuHelperGuardsTest {

    private static String src(String rel) throws Exception {
        // Gradle 单测工作目录恒为模块项目目录 → 相对路径稳定
        File f = new File(rel);
        assertTrue("源码文件不存在: " + rel, f.isFile());
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    /** 取 methodBody：从签名行起、到下一个成员起始（/**、@Override、带修饰符的成员声明）为止。 */
    private static String methodBody(String all, String signature) {
        int start = all.indexOf(signature);
        assertTrue("找不到方法: " + signature, start >= 0);
        int end = all.length();
        String[] markers = {"\n    /**", "\n    @Override", "\n    private ", "\n    public ", "\n    protected ", "\n    static "};
        for (String m : markers) {
            int i = all.indexOf(m, start + signature.length());
            if (i >= 0 && i < end) end = i;
        }
        return all.substring(start, end);
    }

    @Test
    public void helper_hasCurrentKeyDeliveryGate() throws Exception {
        String s = src("src/main/java/com/jerocine/player/PlayerDanmuHelper.java");
        // 切集后旧集在途响应必须只进池不回调（防错集弹幕污染新集）
        assertTrue("回调门槛缺失: !keyFinal.equals(currentKey)",
                s.contains("!keyFinal.equals(currentKey)"));
        // 门槛键必须在请求发起/命中时更新
        assertTrue("currentKey 更新缺失", s.contains("currentKey = key;"));
    }

    @Test
    public void activity_rebuildsDanmuHelperOnNewIntent() throws Exception {
        String body = methodBody(src("src/main/java/com/jerocine/player/PlayerActivity.java"),
                "protected void onNewIntent");
        // singleTop 换片不重建 helper 会拿旧片名/年份拉旧片弹幕灌进新片（宁错）
        assertTrue("onNewIntent 必须重建 danmuHelper(createDanmuHelper)",
                body.contains("createDanmuHelper()"));
    }

    @Test
    public void activity_skipsDanmuFetchWhenDisabled() throws Exception {
        String body = methodBody(src("src/main/java/com/jerocine/player/PlayerActivity.java"),
                "public void updateTitleForCurrent");
        // 关开关 = 不拉取（对齐 web），否则白耗接口且服务端限流被无用请求占掉
        assertTrue("弹幕重拉钩子必须带 danmuEnabled 守卫",
                body.contains("danmuEnabled && danmuHelper != null"));
    }

    @Test
    public void helper_collectsTitlePoolOnlyWhenBridgeOrAnchorPossible() throws Exception {
        String s = src("src/main/java/com/jerocine/player/PlayerDanmuHelper.java");
        // 2026-12-25 性能复核: 主线程收全量集名池只发生在「触发但无自带期号」——
        // 第N集自带期号 ⇒ 免收池（免掉 24源×N集 的主线程分配与拷贝）
        assertTrue("集名池必须按需收集",
                s.contains("curKey.triggered() && curKey.num <= 0"));
        assertTrue("免收集必须传空池", s.contains("? collectAllTitles() : new String[0]"));
    }

    @Test
    public void helper_aggregateTimeoutMatchesServerWorstCase() throws Exception {
        // 2026-12-25 修复: 服务端聚合冷路径 6-10s+（自身超时 30s）, 客户端 10s 读超时必挂
        // ⇒ 所有影片都「无弹幕」。对齐 30s。
        String s = src("src/main/java/com/jerocine/player/PlayerDanmuHelper.java");
        assertTrue("callTimeout 必须 30s", s.contains("callTimeout(30, java.util.concurrent.TimeUnit.SECONDS)"));
        assertTrue("readTimeout 必须 25s", s.contains("readTimeout(25, java.util.concurrent.TimeUnit.SECONDS)"));
    }

    @Test
    public void activity_danmuButtonRoutesViaHostAndDotRendersOnInit() throws Exception {
        String helper = src("src/main/java/com/jerocine/player/PlayerDialogHelper.java");
        String activity = src("src/main/java/com/jerocine/player/PlayerActivity.java");
        // 弹幕按钮分流(关→开 / 开→设置面板)经 Host.onDanmuButtonClicked
        assertTrue("弹幕按钮必须走 onDanmuButtonClicked 分流",
                helper.contains("danmu.setOnClickListener(b -> session.host().onDanmuButtonClicked())"));
        // 状态点初始渲染修复: 控制条显隐时重渲染弹幕状态点, 重开影片不再显示成关
        assertTrue("控制条显隐必须重渲染弹幕状态点",
                activity.contains("renderDanmuSwitch(danmuEnabled)"));
        // 空结果也回调(弱化按钮依赖)
        assertTrue("helper 空结果必须也回调(弱化提示依赖)",
                src("src/main/java/com/jerocine/player/PlayerDanmuHelper.java")
                        .contains("callback.onDanmu(keyFinal, items);"));
    }
@Test
    public void panel_labelMustNotBeAddedToTwoParents() throws Exception {
        // 2026-12-25 真机实锤(am_crash): 透明度 label 先 ll.addView 再 row.addView ⇒
        // IllegalStateException(child already has a parent), 点弹幕按钮必闪退。
        // 防回潮: 任何「同一 View 被 addView 两次」的结构不得重现 —— 现面板已改档位平铺
        // (label 并入行内, 无独立 label 预挂), 断言双 parent 反模式与「关闭弹幕」旧按钮均不得回潮。
        String s = src("src/main/java/com/jerocine/player/PlayerDialogHelper.java");
        assertFalse("透明度 label 不得预挂 ll(双 parent 崩溃回潮)",
                s.contains("ll.addView(opacityLabel)"));
        assertFalse("closeDanmu 旧按钮已改 Switch 行, 不得回潮", s.contains("closeDanmu"));
        // 弹幕开关用跳过同款 Switch 行(2026-12-25 用户口径)
        assertTrue("弹幕面板缺少 Switch 开关行", s.contains("Switch danmuSw"));
    }
@Test
    public void panel_presetRowsFlatNotCycler() throws Exception {
        // 2026-12-25 用户口径: 档位直接平铺显示, 不用 ‹› 增减按钮 —— makeCycleRow 不得回潮
        String s = src("src/main/java/com/jerocine/player/PlayerDialogHelper.java");
        assertFalse("增减按钮行(makeCycleRow)已删, 回潮即违口径", s.contains("makeCycleRow"));
        assertTrue("档位平铺组件缺失", s.contains("private LinearLayout makePresetRow"));
        // 焦点框不被遮挡: 紧凑口径必须抬 Z(translationZ) 且行/面板容器不裁剪
        assertTrue("紧凑按钮必须聚焦抬 Z", s.contains("setTranslationZ(hasFocus ? 8f : 0f)"));
        assertTrue("面板容器必须关闭裁剪", s.contains("ll.setClipChildren(false)"));
    }

    @Test
    public void overlay_createDanmakuMustPassContext() throws Exception {
        // 2026-12-25 真机实锤(parse built n=0): 单参 createDanmaku(int) 用静态 sLastConfig(null)
        // 每条返回 null -> 全屏无弹幕。必须走带 mContext 的重载。
        String s = src("src/main/java/com/jerocine/player/PlayerDanmuOverlay.java");
        assertTrue("必须用双参 createDanmaku(type, mContext)",
                s.contains(".createDanmaku(PlayerDanmuLogic.dfmTypeOf(it.mode), mContext)"));
    }

    @Test
    public void overlay_parserMustSetTimerAndUniqueIndex() throws Exception {
        // 2026-12-25 真机实锤(visibleN 恒 0 / danmakuShown 从未回调): BaseDanmaku.isTimeOut() 在
        // mTimer == null 时直接返回 true → 渲染器消费第一条就 recycle+CONTINUE, 一条也画不出来。
        String s = src("src/main/java/com/jerocine/player/PlayerDanmuOverlay.java");
        assertTrue("parser 必须 d.setTimer(mTimer)（否则 isTimeOut 恒 true 全部被跳过）",
                s.contains("d.setTimer(mTimer)"));
        assertTrue("必须逐条赋唯一 index（否则同时间戳被 TreeSet 当重复丢弃）",
                s.contains("d.index = seq++"));
    }

    @Test
    public void overlay_alwaysPreventsOverlapping_noConfig() throws Exception {
        // 2026-12-25 用户口径: 防重叠固定开、不做配置项（不加设置行/偏好键）
        String s = src("src/main/java/com/jerocine/player/PlayerDanmuOverlay.java");
        assertTrue("必须调用 ctx.setOverlapping(map)（DFM 防重叠配置）", s.contains("ctx.setOverlapping(preventOverlap)"));
        assertTrue("四类都要开防重叠（SCROLL_RL/LR + FIX_TOP/BOTTOM）",
                s.contains("preventOverlap.put(BaseDanmaku.TYPE_SCROLL_RL, true)")
                        && s.contains("preventOverlap.put(BaseDanmaku.TYPE_SCROLL_LR, true)")
                        && s.contains("preventOverlap.put(BaseDanmaku.TYPE_FIX_TOP, true)")
                        && s.contains("preventOverlap.put(BaseDanmaku.TYPE_FIX_BOTTOM, true)"));
        String a = src("src/main/java/com/jerocine/player/PlayerActivity.java");
        String d = src("src/main/java/com/jerocine/player/PlayerDialogHelper.java");
        assertFalse("防重叠不得有偏好键配置项", a.contains("PREF_DANMU_OVERLAP") || a.contains("danmu_overlap_guard"));
        assertFalse("防重叠不得有设置面板行", d.contains("防重叠"));
    }

    @Test
    public void activity_danmuDefaultOff_likeWeb() throws Exception {
        // 2026-12-25 用户口径: 新用户初始关闭（对齐 web jc-danmaku 默认 false）
        String a = src("src/main/java/com/jerocine/player/PlayerActivity.java");
        assertTrue("PREF_DANMU_ENABLED 缺省值必须为 false(新用户默认关)",
                a.contains("getBoolean(PREF_DANMU_ENABLED, false)"));
    }
}
