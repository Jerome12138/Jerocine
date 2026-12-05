package com.jerocine.player;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * API 24+ 方法守卫：minSdk 21 且无 coreLibraryDesugaring 时，
 * {@code player-core} 与 {@code tvshell} 的 main 源码里不得出现下列 Java 8 方法。
 *
 * <p>为什么：Android 6（API 23）上这些方法不存在，链接期直接
 * {@code NoClassDefFoundError}（2026-10-15 坚果投影实测 {@code java.util.function}）。
 * lint {@code NewApi} 是 fatal，但 lint 只跑 Gradle 任务；本测试把同一口径
 * 变成可被任何 JVM 单测执行的一层门禁。
 *
 * <p>为什么用精确片段而不是泛化 {@code \.sort\(}：{@code Collections.sort} /
 * {@code Arrays.sort} 是 API 1 就有的合法调用（{@code CrashLog:186/233}、
 * {@code DownloadActivity:804}、{@code DownloadQueueOrder:63}），
 * 泛化会误伤它们，把守卫变成噪声。
 *
 * <p>纯 JVM 可测，无 Android 依赖。
 */
public final class Api24MethodGuardTest {

    /**
     * 禁用片段（精确形态）。
     *
     * <p>{@code sorted.sort(} 与 {@code .sort(Integer::compareTo)} 对应
     * {@code List#sort}（API 24）；{@code .putIfAbsent(} 对应
     * {@code Map#putIfAbsent}（API 24）；{@code .computeIfAbsent(} 同；
     * {@code .removeIf(} 对应 {@code Collection#removeIf}（API 24）；
     * {@code .codePoints()} 对应 {@code CharSequence#codePoints}（API 24）；
     * {@code IntStream.toArray} 同；{@code ConcurrentHashMap.newKeySet(} 同。
     */
    private static final String[] FORBIDDEN = {
            "ConcurrentHashMap.newKeySet(",
            ".putIfAbsent(",
            ".computeIfAbsent(",
            ".removeIf(",
            ".codePoints()",
            "IntStream.toArray",
            ".sort(Integer::compareTo)",
            "sorted.sort(",
    };

    /** 扫描目录（相对 android/ 工程根）。 */
    private static final String[] SCAN_DIRS = {
            "player-core/src/main/java",
            "tvshell/src/main/java",
    };

    @Test
    public void mainSourcesMustNotUseJava8ApisAboveMinSdk() throws IOException {
        File androidRoot = resolveAndroidRoot();
        assertTrue("定位不到 android/ 工程根，守卫无法执行", androidRoot != null);

        List<String> violations = new ArrayList<>();
        int scannedFiles = 0;

        for (String dir : SCAN_DIRS) {
            File root = new File(androidRoot, dir);
            if (!root.isDirectory()) {
                violations.add("缺少扫描目录: " + root.getAbsolutePath());
                continue;
            }
            List<File> sources = new ArrayList<>();
            collectSources(root, sources);
            for (File f : sources) {
                scannedFiles++;
                checkFile(androidRoot, f, violations);
            }
        }

        assertTrue("守卫没扫到任何源码，判据失效", scannedFiles > 0);

        if (!violations.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            sb.append("发现 ").append(violations.size())
                    .append(" 处 API 24+ 用法（minSdk 21 无 desugaring，Android 6 会 NoClassDefFoundError）:\n");
            for (String v : violations) {
                sb.append("  - ").append(v).append('\n');
            }
            sb.append("修法：改用自定义接口 / Collections.sort / 迭代器 remove / 手动 containsKey");
            fail(sb.toString());
        }
    }

    private static void checkFile(File androidRoot, File file, List<String> violations) throws IOException {
        String rel = androidRoot.toPath().relativize(file.toPath()).toString().replace('\\', '/');
        List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        for (int i = 0; i < lines.size(); i++) {
            String raw = lines.get(i);
            String trimmed = raw.trim();
            // 跳过注释行，避免注释里的历史说明被误报
            if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) {
                continue;
            }
            for (String pattern : FORBIDDEN) {
                if (raw.contains(pattern)) {
                    violations.add(rel + ":" + (i + 1) + " 命中 `" + pattern + "`");
                }
            }
        }
    }

    private static void collectSources(File dir, List<File> out) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File c : children) {
            if (c.isDirectory()) {
                collectSources(c, out);
            } else if (c.getName().endsWith(".java") || c.getName().endsWith(".kt")) {
                out.add(c);
            }
        }
    }

    /**
     * 从 user.dir 向上找含 {@code settings.gradle} 的 android 工程根。
     * 单测工作目录可能是 android/ 或 android/player-core/，两种都覆盖。
     */
    private static File resolveAndroidRoot() {
        File dir = new File(System.getProperty("user.dir", ".")).getAbsoluteFile();
        for (int depth = 0; dir != null && depth < 6; depth++) {
            if (new File(dir, "settings.gradle").isFile()
                    && new File(dir, "player-core").isDirectory()) {
                return dir;
            }
            dir = dir.getParentFile();
        }
        return null;
    }
}