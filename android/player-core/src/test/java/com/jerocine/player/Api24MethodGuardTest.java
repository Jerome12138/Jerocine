package com.jerocine.player;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * API 24+ 方法守卫（minSdk 21 + core library desugaring 口径）。
 *
 * <p><b>2026-12-05 口径变更</b>：M1 Task 9 开启 core library desugaring 后，
 * 判断边界从「所有 Java 8 API 都禁止」改为「<b>desugar_jdk_libs 白名单之外</b>的禁止」。
 * <ul>
 *   <li>白名单（{@link #ALLOWED_BY_DESUGAR}）：{@code java.util.function} /
 *       {@code java.util.stream} / {@code java.time} / {@code java.util.Optional}
 *       —— 由 desugar 补齐，minSdk 21 可用，<b>不再禁止</b>。</li>
 *   <li>白名单之外（{@link #FORBIDDEN}）：{@code List#sort}、{@code Map#putIfAbsent}、
 *       {@code Collection#removeIf}、{@code String#codePoints}、
 *       {@code ConcurrentHashMap.newKeySet}、{@code IntStream.toArray} ——
 *       这些是<b>库方法</b>，desugaring 不重写，minSdk 21 上仍
 *       {@code NoClassDefFoundError}，继续禁止。</li>
 * </ul>
 *
 * <p>同时校验三个模块的 build 文件确实开了 desugaring —— 否则上面那条豁免就变成
 * 「配置没开、守卫却放行」的假绿。
 *
 * <p>为什么用精确片段而不是泛化 {@code \.sort\(}：{@code Collections.sort} /
 * {@code Arrays.sort} 是 API 1 就有的合法调用，泛化会误伤它们。
 */
public final class Api24MethodGuardTest {

    /** desugar_jdk_libs 白名单：这些片段<b>允许</b>出现（minSdk 21 由 desugar 补齐）。 */
    private static final String[] ALLOWED_BY_DESUGAR = {
            "java.util.function",
            "java.util.stream",
            "java.time.",
            "java.util.Optional",
    };

    /**
     * 白名单之外、desugaring 不覆盖的片段（精确形态）。
     *
     * <p>{@code .putIfAbsent(} / {@code .computeIfAbsent(} 是 {@code Map}（API 24）；
     * {@code .removeIf(} 是 {@code Collection}（API 24）；
     * {@code .codePoints()} 是 {@code CharSequence}（API 24）；
     * {@code ConcurrentHashMap.newKeySet(} / {@code IntStream.toArray} / {@code List#sort} 同。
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

    private static final String[] SCAN_DIRS = {
            "player-core/src/main/java",
            "tvshell/src/main/java",
            // M2: shell-core 与 player-core 同口径（minSdk 21，不开 desugaring），
            // 白名单外 API 同样禁止，纳入扫描以免新模块成为漏网口。
            "shell-core/src/main/java",
    };

    /** 三个模块的 build 文件（desugaring 必须都开）。 */
    private static final String[] BUILD_FILES = {
            "player-core/build.gradle",
            "tvshell/build.gradle.kts",
            "app/build.gradle",
    };

    // ---------------------------------------------------------------- 主断言 1

    @Test
    public void mainSourcesMustNotUseApisOutsideDesugarWhitelist() throws IOException {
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
                    .append(" 处 desugaring 白名单之外、minSdk 21 上仍会 NoClassDefFoundError 的用法:\n");
            for (String v : violations) {
                sb.append("  - ").append(v).append('\n');
            }
            sb.append("修法：改用 API 1 等价写法（Collections.sort / 迭代器 remove / 手动 containsKey）");
            fail(sb.toString());
        }
    }

    // ---------------------------------------------------------------- 主断言 2

    /**
     * 三个模块必须真的开启 core library desugaring。
     * 少了这一条，{@link #ALLOWED_BY_DESUGAR} 的豁免就是假绿。
     */
    @Test
    public void allModulesMustEnableCoreLibraryDesugaring() throws IOException {
        File androidRoot = resolveAndroidRoot();
        assertTrue("定位不到 android/ 工程根", androidRoot != null);

        List<String> missing = new ArrayList<>();
        for (String rel : BUILD_FILES) {
            File f = new File(androidRoot, rel);
            if (!f.isFile()) {
                missing.add(rel + " 不存在");
                continue;
            }
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            boolean enabled = text.contains("coreLibraryDesugaringEnabled true")
                    || text.contains("isCoreLibraryDesugaringEnabled = true");
            if (!enabled) {
                missing.add(rel + " 缺 coreLibraryDesugaringEnabled");
            }
            if (!text.contains("desugar_jdk_libs")) {
                missing.add(rel + " 缺 coreLibraryDesugaring 依赖");
            }
        }
        if (!missing.isEmpty()) {
            fail("desugaring 未在全部模块开启:\n  - " + String.join("\n  - ", missing));
        }
    }

    // ---------------------------------------------------------------- 边界（白名单/禁止）

    /** 白名单内 API 必须被放行 —— 否则「已 desugar 允许」只是文档口径，不是测试口径。 */
    @Test
    public void desugarWhitelistedApisAreAllowed() {
        assertTrue(scanLine("import java.util.function.Consumer;").isEmpty());
        assertTrue(scanLine("List<String> l = s.collect(java.util.stream.Collectors.toList());").isEmpty());
        assertTrue(scanLine("LocalDate d = java.time.LocalDate.now();").isEmpty());
        assertTrue(scanLine("java.util.Optional<String> o = java.util.Optional.of(\"x\");").isEmpty());
    }

    /** 白名单之外仍必须被拦 —— 这条不许因为开了 desugaring 而放松。 */
    @Test
    public void nonWhitelistedApisAreStillForbidden() {
        assertFalse(scanLine("done.putIfAbsent(k, v);").isEmpty());
        assertFalse(scanLine("groups.computeIfAbsent(g, x -> new ArrayList<>());").isEmpty());
        assertFalse(scanLine("recent.removeIf(r -> true);").isEmpty());
        assertFalse(scanLine("int[] cps = s.codePoints().toArray();").isEmpty());
        assertFalse(scanLine("Set<String> s = ConcurrentHashMap.newKeySet();").isEmpty());
        assertFalse(scanLine("out.sort(Integer::compareTo);").isEmpty());
        assertFalse(scanLine("sorted.sort((a, b) -> 0);").isEmpty());
    }

    // ---------------------------------------------------------------- 实现

    /** 单行扫描：返回该行命中的禁止片段（白名单内的不算）。 */
    private static List<String> scanLine(String raw) {
        List<String> hits = new ArrayList<>();
        String trimmed = raw.trim();
        if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) {
            return hits;
        }
        for (String pattern : FORBIDDEN) {
            if (raw.contains(pattern)) {
                hits.add(pattern);
            }
        }
        return hits;
    }

    private static void checkFile(File androidRoot, File file, List<String> violations) throws IOException {
        String rel = androidRoot.toPath().relativize(file.toPath()).toString().replace('\\', '/');
        List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        for (int i = 0; i < lines.size(); i++) {
            for (String hit : scanLine(lines.get(i))) {
                violations.add(rel + ":" + (i + 1) + " 命中 `" + hit + "`");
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