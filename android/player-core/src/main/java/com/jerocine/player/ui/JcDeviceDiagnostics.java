package com.jerocine.player.ui;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import android.webkit.WebView;

import com.jerocine.player.data.CrashLog;

/**
 * 设备诊断信息收集 —— 单包双壳**共用一份**。
 *
 * 合并前这里有两份等价实现（tv 壳 {@code com.jerocine.tv.ui.DeviceDiagnostics} 与
 * web 壳 {@code WebShellActivity.showDeviceDiagnostics()} 内联），同一个"设备诊断"
 * 菜单项在两壳显示的字段还不一致。合并后统一收敛到这里（细则 §5.1 / §9 步骤 5.5）。
 *
 * 核心目的：判断当前设备能不能跑 **Web 容器壳**（Capacitor，界面跑在系统 WebView 里）。
 * 单包双壳的设备能力路由器见 {@code com.jerocine.app.DeviceProbe}，两者**同一套阈值、
 * 同一份 WebView 探测**（{@link #webViewMajorOrZero}）—— 阈值与取数都必须同源，避免
 * "诊断说能跑、路由判原生"的口径分裂。
 *
 * 判定规则（与前端 vite 构建目标对齐）：
 *  - WebView 内核 Chrome &lt; 61 → 不推荐 Web 容器（现代产物跑不动; 61 以下 ESM 语法支持残缺）
 *  - 内存 &lt; 2GB → 不推荐（WebView 常驻内存压力大）
 *  - 两者都不触发 → 支持
 *
 * ⚠️ 不判"Android 版本够不够装"：合并后只有一个 APK（minSdk 21，低配也装得上），
 *    版本低只会被路由进原生壳，不是"装不上"的问题。
 */
public final class JcDeviceDiagnostics {

    // ---- 路由 / 诊断共用的设备能力阈值（单一来源，DeviceProbe 引用） ----

    /** 能跑 WebView 壳的最低 Android SDK（API 24 = 7.0）；低于它路由进原生壳 */
    public static final int MIN_SDK = com.jerocine.shell.motion.VisualTierResolver.MIN_SDK;

    /**
     * Web 前端产物要求的最低 Chromium 内核主版本。
     * 2026-10-15 起 web 走低版本兼容打包(build.target es2018 + plugin-legacy chrome61 +
     * core-js modernPolyfills), 61~86 的老 WebView 也能跑 —— 门槛从 87 降到 61。
     * 硬地板是 Vue 3 的 Proxy 依赖(Chrome 49), 61 留了 ESM/dynamic-import(63 起全)的余量。
     */
    public static final int MIN_WEBVIEW_MAJOR = 61;

    /** Web 容器可接受的最低总内存(GB) */
    public static final long MIN_MEMORY_GB = com.jerocine.shell.motion.VisualTierResolver.MIN_MEMORY_GB;

    /** API 21-25 上 WebView 独立更新包的常见包名(26+ 直接问系统, 见 installedWebViewMajor) */
    private static final String[] WEBVIEW_PACKAGES = {
            "com.google.android.webview", "com.android.webview"};

    private JcDeviceDiagnostics() {}

    /**
     * 当前 WebView 内核主版本；读不到返回 0。
     *
     * <p><b>路由({@code DeviceProbe})与诊断页共用这一份实现</b> —— 两处口径必须一致,
     * 否则会出现"诊断页说满足 Web 容器条件、路由却判原生壳"的矛盾。2026-10-12 真机实测:
     * 路由原先自己反射 {@code WebView.getCurrentWebViewPackageName()}, 该 API 已废弃,
     * 在新系统上取不到值而返回 0 → AUTO 恒判原生壳(API 37 设备 WebView 实为 Chrome 150,
     * 明明达标却一直进不了 Web 壳)。</p>
     *
     * <p>轻量: 只读包信息, <b>不构造 WebView</b>(不触发内核加载), 任意线程可调。</p>
     */
    public static int webViewMajorOrZero(Context context) {
        Integer major = installedWebViewMajor(context);
        return major == null ? 0 : major;
    }

    /** 已安装 WebView 的内核主版本；读不到返回 null(调用方决定兜底)。 */
    private static Integer installedWebViewMajor(Context context) {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                PackageInfo pkg = WebView.getCurrentWebViewPackage();
                if (pkg != null) return majorOf(pkg.versionName);
            } catch (Exception ignored) {
                // 落到按包名探测
            }
        }
        for (String pkgName : WEBVIEW_PACKAGES) {
            try {
                PackageInfo pi = context.getPackageManager().getPackageInfo(pkgName, 0);
                Integer major = majorOf(pi.versionName);
                if (major != null) return major;
            } catch (Exception ignored) {
                // 继续试下一个包名
            }
        }
        return null;
    }

    /** 一次采集到的设备信息快照（纯数据，便于单测直接构造）。 */
    public static final class Info {
        public final String manufacturer;
        public final String model;
        public final String androidRelease;
        public final int sdkInt;
        public final String abi;
        public final String webView;
        /** WebView 内核主版本；解析不到为 null */
        public final Integer chromeMajor;
        public final String resolution;
        public final float density;
        public final long totalRamMB;
        public final long availRamMB;
        public final String appVersion;

        public Info(String manufacturer, String model, String androidRelease, int sdkInt,
                    String abi, String webView, Integer chromeMajor, String resolution,
                    float density, long totalRamMB, long availRamMB, String appVersion) {
            this.manufacturer = manufacturer;
            this.model = model;
            this.androidRelease = androidRelease;
            this.sdkInt = sdkInt;
            this.abi = abi;
            this.webView = webView;
            this.chromeMajor = chromeMajor;
            this.resolution = resolution;
            this.density = density;
            this.totalRamMB = totalRamMB;
            this.availRamMB = availRamMB;
            this.appVersion = appVersion;
        }

        /** 能否跑 Web 容器壳（内核与内存两条阈值；读不到的值不阻塞判定） */
        public boolean supportsWebShell() {
            boolean chromeOk = chromeMajor == null || chromeMajor >= MIN_WEBVIEW_MAJOR;
            // D6（2026-12-05 已定）：读到 0 = 不达标 —— 与 VisualTierResolver 同口径；
            // 旧写法把 0 当达标，会把读不到内存的老设备判成能跑 Web 壳。
            boolean ramOk = totalRamMB > 0L && totalRamMB >= MIN_MEMORY_GB * 1024L;
            return chromeOk && ramOk;
        }

        /** 一句话判定 + 处置建议（用户在设置里能自行切壳） */
        public String verdict() {
            if (chromeMajor != null && chromeMajor < MIN_WEBVIEW_MAJOR) {
                return "本机 WebView 内核 Chrome " + chromeMajor + " 过旧，Web 容器界面可能白屏/错乱；"
                        + "可在「设置 → 壳模式」固定为「原生」。";
            }
            if (totalRamMB > 0 && totalRamMB < MIN_MEMORY_GB * 1024L) {
                return "本机内存 " + totalRamMB + "MB 偏小，Web 容器可能卡顿；"
                        + "如有异常可在「设置 → 壳模式」固定为「原生」。";
            }
            if (chromeMajor != null) {
                return "本机满足 Web 容器运行条件(Android " + androidRelease
                        + " / WebView Chrome " + chromeMajor + ")。";
            }
            return "本机 WebView 内核版本未知；若界面异常，可在「设置 → 壳模式」固定为「原生」。";
        }

        /** 纯文本汇总（可一键复制发给维护者） */
        public String toText() {
            StringBuilder sb = new StringBuilder();
            sb.append("设备型号: ").append(manufacturer).append(' ').append(model).append('\n');
            sb.append("Android: ").append(androidRelease).append(" (API ").append(sdkInt).append(")\n");
            sb.append("ABI: ").append(abi).append('\n');
            sb.append("浏览器内核: ").append(webView).append('\n');
            sb.append("分辨率: ").append(resolution).append(" (density=").append(density).append(")\n");
            sb.append("内存: 总计 ").append(totalRamMB).append(" MB, 可用 ").append(availRamMB).append(" MB\n");
            sb.append("应用版本: ").append(appVersion).append('\n');
            sb.append("判定: ").append(supportsWebShell() ? "可跑 Web 容器壳" : "建议使用原生壳");
            return sb.toString();
        }
    }

    /**
     * 采集设备诊断信息。
     * 需在 UI 线程调用（兜底分支要构造 {@link WebView} 取 UA 时需要 Looper）。
     */
    public static Info collect(Context context) {
        WebViewInfo wv = webViewInfo(context);

        String resolution = "未知";
        float density = 0f;
        try {
            WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            DisplayMetrics metrics = new DisplayMetrics();
            if (wm != null) {
                @SuppressWarnings("deprecation")
                DisplayMetrics real = new DisplayMetrics();
                wm.getDefaultDisplay().getRealMetrics(real);
                metrics = real;
            }
            resolution = metrics.widthPixels + "×" + metrics.heightPixels;
            density = metrics.density;
        } catch (Exception ignored) {
            // 分辨率读不到不影响其余诊断项
        }

        long totalRamMB = 0L;
        long availRamMB = 0L;
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                totalRamMB = mi.totalMem / 1024 / 1024;
                availRamMB = mi.availMem / 1024 / 1024;
            }
        } catch (Exception ignored) {
        }

        return new Info(
                blankTo(Build.MANUFACTURER, "unknown"),
                blankTo(Build.MODEL, "unknown"),
                blankTo(Build.VERSION.RELEASE, "unknown"),
                Build.VERSION.SDK_INT,
                (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0)
                        ? Build.SUPPORTED_ABIS[0] : "未知",
                wv.description,
                wv.major,
                resolution,
                density,
                totalRamMB,
                availRamMB,
                versionLabel(context));
    }

    /** 用项目统一的 JcDialog 展示（铁律：不手写 AlertDialog.Builder）。 */
    public static void show(Activity activity) {
        show(activity, null);
    }

    /**
     * 同 {@link #show(Activity)}，另附 web 壳的「Web 视口」快照行。
     *
     * @param rawWebViewSnapshot web 壳对 WebView 执行视口快照 JS 的 evaluateJavascript
     *                           回调原值（JSON 引号串，格式见 {@link #formatWebViewport}）；
     *                           传 null（原生壳/WebView 未就绪）则不显示该行。
     */
    public static void show(Activity activity, String rawWebViewSnapshot) {
        Info info = collect(activity);
        // 附最近一次未捕获崩溃的摘要(CrashLog 环形落盘, 见 data/CrashLog) ——
        // 诊断文本可一键复制发给维护者, 远程取证不用再让用户 adb logcat。
        String crashSummary = CrashLog.latestSummary(activity);
        String text = info.toText();
        // M4 Task 24 shell policy diagnostic (display only, not a decision input).
        try {
            com.jerocine.shell.platform.KeyValueStore kv =
                    new com.jerocine.shell.platform.SharedPrefsStore(
                            activity.getSharedPreferences(com.jerocine.shell.settings.ShellPrefs.NAME,
                                    android.content.Context.MODE_PRIVATE));
            com.jerocine.shell.router.ShellPolicy sp =
                    com.jerocine.shell.router.ShellPolicyStore.INSTANCE.load(kv);
            boolean hasTs = kv.getString(
                    com.jerocine.shell.settings.ShellPrefs.KEY_SHELL_POLICY_TS, null) != null;
            boolean userSet = kv.getString(
                    com.jerocine.shell.settings.ShellPrefs.KEY_SHELL_MODE, null) != null;
            String src = (hasTs && !"auto".equals(sp.getDefault())) ? "remote"
                    : (userSet ? "local" : "default");
            int bucket = com.jerocine.shell.router.InstallId.INSTANCE.bucket("install");
            text = text + "\n" + "policy=" + sp.getDefault() + " bucket=" + bucket + " source=" + src;
        } catch (Throwable ignored) {
            // diagnostic line failure must not break the rest of the report
        }
        String web = formatWebViewport(rawWebViewSnapshot);
        if (web != null) {
            // Web 视口行紧跟物理「分辨率」行 —— 两组分辨率参数放一起方便对账
            // (CSS 视口 = 物理宽 ÷ dpr, 1080p 电视 dpr=2 → 960 CSS 视口, 页面整体 2x 显示属预期)
            int resLine = text.indexOf("分辨率:");
            if (resLine >= 0) {
                int eol = text.indexOf('\n', resLine);
                if (eol >= 0) {
                    text = text.substring(0, eol + 1) + web + '\n' + text.substring(eol + 1);
                } else {
                    text = text + '\n' + web;
                }
            } else {
                text = text + '\n' + web;
            }
        }
        if (crashSummary != null) {
            text += "\n最近崩溃: " + crashSummary;
        }
        JcDialog.message(activity)
                .title("设备诊断")
                .message(text)
                .confirmButton("关闭")
                .show();
    }

    /**
     * 解析 web 壳注入的视口快照，格式化成一行诊断文本（纯函数，便于单测）。
     *
     * <p>数据来源：web 壳（WebShellActivity）打开「设备诊断」前对 WebView 执行
     * {@code JSON.stringify({innerW, innerH, docW, docH, dpr, mode})}。这组值回答
     * 「页面按多宽排版 / 是不是 2x 设备 / 有没有横向溢出」—— 原独立诊断弹窗
     * （showDiagToast）在 6897a22 死代码出清时删除，2026-11-08 把有价值的
     * 视口半组并回本诊断页；UA 不补（「浏览器内核」行已覆盖）。</p>
     *
     * @param rawJsValue evaluateJavascript 回调原值（JSON 引号串）；
     *                   null / "null" / 解析失败返回 null（调用方不显示该行）
     * @return 形如 {@code Web 视口: 960×540 (dpr=2, mode=tv); 内容 960×1180} 的单行；
     *         docW &gt; innerW 时追加 {@code ; ⚠ 横向溢出 Npx}
     */
    public static String formatWebViewport(String rawJsValue) {
        String s = rawJsValue == null ? "" : rawJsValue.trim();
        // evaluateJavascript 把 JS 字符串结果再包一层 JSON 引号: "{...}", 内部引号转义 \"
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1).replace("\\\"", "\"");
        }
        if (s.isEmpty() || "null".equals(s)) return null;
        java.util.regex.Matcher err = java.util.regex.Pattern
                .compile("\"err\":\"(.*)\"").matcher(s);
        if (err.find()) return "Web 视口: 取数失败(" + err.group(1) + ")";
        Integer innerW = jsonInt(s, "innerW");
        Integer innerH = jsonInt(s, "innerH");
        Integer docW = jsonInt(s, "docW");
        Integer docH = jsonInt(s, "docH");
        if (innerW == null || innerH == null || docW == null || docH == null) return null;
        java.util.regex.Matcher dpr = java.util.regex.Pattern
                .compile("\"dpr\":(-?\\d+(?:\\.\\d+)?)").matcher(s);
        java.util.regex.Matcher mode = java.util.regex.Pattern
                .compile("\"mode\":\"?(\\w+)\"?").matcher(s);
        StringBuilder line = new StringBuilder("Web 视口: ")
                .append(innerW).append('×').append(innerH)
                .append(" (dpr=").append(dpr.find() ? dpr.group(1) : "?")
                .append(", mode=").append(mode.find() ? mode.group(1) : "?").append(')')
                .append("; 内容 ").append(docW).append('×').append(docH);
        if (docW > innerW) {
            line.append("; ⚠ 横向溢出 ").append(docW - innerW).append("px");
        }
        return line.toString();
    }

    /** 从扁平 JSON 串取整数字段（快照里的宽高恒为整数；取不到/非整数返回 null） */
    private static Integer jsonInt(String json, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"" + key + "\":(-?\\d+)").matcher(json);
        return m.find() ? parseIntOrNull(m.group(1)) : null;
    }

    // ---- internal ----

    private static String blankTo(String s, String fallback) {
        return (s == null || s.trim().isEmpty()) ? fallback : s;
    }

    /**
     * "应用名 版本名(构建号)" —— 读已安装包的真实版本。
     * 库自己的 BuildConfig 在单包合并后不可信（版本来自宿主），必须走 PackageManager。
     */
    private static String versionLabel(Context context) {
        String name = "Jerocine";
        try {
            CharSequence label = context.getApplicationInfo().loadLabel(context.getPackageManager());
            if (label != null && label.toString().trim().length() > 0) name = label.toString();
        } catch (Exception ignored) {
        }
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            if (pi.versionName != null && pi.versionName.length() > 0) {
                return name + " " + pi.versionName + "(" + pi.versionCode + ")";
            }
        } catch (Exception ignored) {
        }
        return name;
    }

    /** (描述, 内核主版本) —— 主版本解析不到为 null */
    private static final class WebViewInfo {
        final String description;
        final Integer major;

        WebViewInfo(String description, Integer major) {
            this.description = description;
            this.major = major;
        }
    }

    private static WebViewInfo webViewInfo(Context context) {
        // 1) API 26+：WebView 实现可独立更新，直接取当前 WebView 包
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                PackageInfo pkg = WebView.getCurrentWebViewPackage();
                if (pkg != null) {
                    return new WebViewInfo(
                            "WebView " + pkg.versionName + " (" + pkg.packageName + ")",
                            majorOf(pkg.versionName));
                }
            } catch (Exception ignored) {
            }
        }
        // 2) API 21-25：WebView 可能是独立更新包，按常见包名探测
        for (String pkgName : WEBVIEW_PACKAGES) {
            try {
                PackageInfo pi = context.getPackageManager().getPackageInfo(pkgName, 0);
                return new WebViewInfo(
                        "WebView " + pi.versionName + " (" + pkgName + ")",
                        majorOf(pi.versionName));
            } catch (Exception ignored) {
            }
        }
        // 3) 兜底：从 UA 解析内核版本（系统内置 WebView）
        try {
            String ua = new WebView(context).getSettings().getUserAgentString();
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("Chrome/(\\d+)(?:\\.\\d+)*").matcher(ua == null ? "" : ua);
            if (m.find()) {
                return new WebViewInfo(
                        "系统内置 WebView (内核 Chrome " + m.group(1) + ")",
                        parseIntOrNull(m.group(1)));
            }
            if (ua != null && ua.length() > 0) {
                return new WebViewInfo("系统内置 WebView (UA: " + ua + ")", null);
            }
        } catch (Exception ignored) {
        }
        return new WebViewInfo("WebView 不可用", null);
    }

    private static Integer majorOf(String versionName) {
        if (versionName == null) return null;
        int dot = versionName.indexOf('.');
        return parseIntOrNull(dot >= 0 ? versionName.substring(0, dot) : versionName);
    }

    private static Integer parseIntOrNull(String s) {
        try {
            return Integer.valueOf(s.trim());
        } catch (Exception e) {
            return null;
        }
    }
}
