package com.jerocine.shell

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * shell-core 的模块边界守卫（规格 §5.4 R3 / R4 / R8）。
 *
 * <p>纯文本扫描：工作目录是模块目录 `android/shell-core`，向上找含 `settings.gradle` 的工程根。
 * 监控 main 源码，丢掉注释行后逐条比：
 * 1. **R3 import 禁令**（整文件文本匹配，不限 import 行）—— core 不得反向依赖壳层/播放器/宿主。
 * 2. **R4 platform 包限定** —— `android.content./graphics./os./net./util.` 与
 *    `androidx.security.`（D5 已定，2026-12-05 并入）只准出现在 `platform` 包的文件里。
 * 3. **R8 包名** —— 包名里不得出现 `ui`、`view` 这两段。
 *
 * <p>「扫描目录不存在」不静默通过：直接 FAIL，否则空目录会变成假绿。
 */
class ModuleBoundaryTest {

    /** R3：core 里一律不许出现的整文件片段。 */
    private val r3Forbidden = listOf(
        "android.view.",
        "android.widget.",
        "android.animation.",
        "android.transition.",
        "android.webkit.",
        "androidx.fragment.",
        "androidx.recyclerview.",
        "androidx.appcompat.",
        "androidx.media3.",
        "com.google.android.material",
        "com.jerocine.player.",
        "com.jerocine.tv.",
        "com.jerocine.app."
    )

    /**
     * R3 的类名型禁令：`android.app.Activity / Fragment / Dialog` 按**类型名边界**匹配。
     *
     * <p>不能用子串 —— `android.app.ActivityManager` 合法（平台包读总内存用），
     * 而子串会把 `Activity` 误判进去。边界保证 `android.app.Activity`（后面不接标识符字符）仍被拦。
     */
    private val r3ForbiddenClasses = Regex("""android\.app\.(Activity|Fragment|Dialog)(?![A-Za-z0-9_])""")

    /**
     * R4：只准出现在 `platform` 包的文件里。
     *
     * <p>`androidx.security.` 由 D5（2026-12-05 用户裁）并入 —— 否则
     * `EncryptedSharedPreferences` 能在 core 任意位置 new，边界守不住。
     */
    private val r4PlatformOnly = listOf(
        "android.content.",
        "android.graphics.",
        "android.os.",
        "android.net.",
        "android.util.",
        "androidx.security."
    )

    @Test
    fun coreMustNotDependOnShellOrPlayerOrHost() {
        val violations = ArrayList<String>()
        scan { file, rel, text ->
            r3Forbidden.forEach { bad ->
                if (text.contains(bad)) {
                    violations.add("$rel 命中 R3 `$bad`")
                }
            }
            r3ForbiddenClasses.findAll(text).forEach { m ->
                violations.add("$rel 命中 R3 `${m.value}`")
            }
        }
        if (violations.isNotEmpty()) {
            fail("shell-core 反向依赖了壳层/播放器/宿主（R3）:\n  - " + violations.joinToString("\n  - "))
        }
    }

    @Test
    fun androidPlatformApisOnlyInPlatformPackage() {
        val violations = ArrayList<String>()
        scan { file, rel, text ->
            if (!rel.contains("/platform/")) {
                r4PlatformOnly.forEach { bad ->
                    if (text.contains(bad)) {
                        violations.add("$rel 命中 R4 `$bad`（只准 platform 包）")
                    }
                }
            }
        }
        if (violations.isNotEmpty()) {
            fail("android.* 出现在 platform 包之外（R4）:\n  - " + violations.joinToString("\n  - "))
        }
    }

    @Test
    fun packageNamesMustNotContainUiOrViewSegments() {
        val violations = ArrayList<String>()
        scan { file, rel, text ->
            val pkg = Regex("""^\s*package\s+([A-Za-z0-9_.]+)""", RegexOption.MULTILINE)
                .find(text)?.groupValues?.get(1) ?: return@scan
            val segments = pkg.split('.')
            if (segments.contains("ui") || segments.contains("view")) {
                violations.add("$rel 包名 `$pkg` 含 ui/view 段（R8）")
            }
        }
        if (violations.isNotEmpty()) {
            fail("core 包名出现 ui/view 段（R8）:\n  - " + violations.joinToString("\n  - "))
        }
    }


    /** R3 类名边界：`android.app.Activity` 必须被拦，`android.app.ActivityManager` 必须放行。 */
    @Test
    fun activityClassBoundaryIsExact() {
        assertTrue(r3ForbiddenClasses.containsMatchIn("import android.app.Activity;"))
        assertTrue(r3ForbiddenClasses.containsMatchIn("android.app.Fragment f"))
        assertFalse(r3ForbiddenClasses.containsMatchIn("import android.app.ActivityManager;"))
    }

    // ---------------------------------------------------------------- 扫描器

    private fun scan(onFile: (File, String, String) -> Unit) {
        val root = resolveAndroidRoot()
        val dir = File(root, "shell-core/src/main/java")
        // 目录必须存在（防路径写错导致静默通过）；空目录允许绿（Task 12 Step 2 的「空模块」态）。
        assertTrue("扫描目录不存在（不允许静默通过）: ${dir.absolutePath}", dir.isDirectory)
        val sources = ArrayList<File>()
        collect(dir, sources)
        sources.forEach { f ->
            val rel = f.absolutePath.replace('\\', '/')
            val text = stripComments(f.readText())
            onFile(f, rel, text)
        }
    }

    private fun collect(dir: File, out: MutableList<File>) {
        dir.listFiles()?.forEach { f ->
            if (f.isDirectory) collect(f, out)
            else if (f.name.endsWith(".kt") || f.name.endsWith(".java")) out.add(f)
        }
    }

    /** 丢注释行，避免历史说明里的类名被误报。 */
    private fun stripComments(text: String): String =
        text.lines().filterNot { line ->
            val t = line.trim()
            t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
        }.joinToString("\n")

    private fun resolveAndroidRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var depth = 0
        while (dir != null && depth < 6) {
            if (File(dir, "settings.gradle").isFile && File(dir, "shell-core").isDirectory) {
                return dir
            }
            dir = dir.parentFile
            depth++
        }
        throw IllegalStateException("定位不到 android/ 工程根（user.dir=${System.getProperty("user.dir")}）")
    }
}