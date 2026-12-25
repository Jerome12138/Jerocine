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
        // 防回潮: ll.addView(opacityLabel) 不得再次出现 —— label 只经 makeCycleRow 挂进 row。
        String s = src("src/main/java/com/jerocine/player/PlayerDialogHelper.java");
        assertFalse("透明度 label 不得预挂 ll(双 parent 崩溃回潮)",
                s.contains("ll.addView(opacityLabel)"));
        // 修复后 show() 返回 AlertDialog 供「关闭弹幕」收起面板
        assertTrue("面板关闭按钮需要 panelRef 句柄", s.contains("panelRef[0] = com.jerocine.player.ui.JcDialog"));
    }
}
