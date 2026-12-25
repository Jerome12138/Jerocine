package com.jerocine.player;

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
}
