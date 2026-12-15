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
 * 设备诊断信息收集（2026-12-14：Web 壳删除后只剩这一个入口）。
 *
 * 展示机型/系统/内核/分辨率/内存/应用版本，**一键复制发给维护者**，远程排障不用再让用户
 * adb logcat。判定口径与原生壳的 LITE/FULL 档位（{@code VisualTierResolver}）同源：
 * 同一套 {@code MIN_MEMORY_GB} / {@code MIN_SDK} / WebView 主版本读取实现 ——
 * 阈值与取数必须同源，否则会出现"诊断说能跑、档位却判精简"的口径分裂。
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


        /**
         * 一句话判定：这台机器跑的是精简档还是完整档。
         *
         * 2026-12-14：原来这里回答"能不能跑 Web 容器壳"，Web 壳删除后改答**视觉档位**
         * （与 `VisualTierResolver.resolve` 同一套阈值，用户在诊断里看到的档位与设置里的
         * 动效档位是同一个判定）。
         */
        public String verdict() {
            if (totalRamMB <= 0L) {
                return "内存读不到（按不达标处理）→ 精简档（关闭模糊/转场/预取）。";
            }
            if (totalRamMB < MIN_MEMORY_GB * 1024L) {
                return "本机内存 " + totalRamMB + "MB 偏小 → 精简档（关闭模糊/转场/预取）。";
            }
            if (sdkInt < MIN_SDK) {
                return "本机 Android " + androidRelease + " 低于推荐版本 → 精简档。";
            }
            return "本机满足完整档条件（Android " + androidRelease + " / 内存 " + totalRamMB + "MB）。";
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
            sb.append("视觉档位: ").append(
                    (totalRamMB > 0L && totalRamMB >= MIN_MEMORY_GB * 1024L && sdkInt >= MIN_SDK)
                            ? "完整（FULL）" : "精简（LITE）");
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

    /** 展示设备诊断（可一键复制）。用项目统一的 JcDialog（铁律：不手写 AlertDialog.Builder）。 */
    public static void show(Activity activity) {
        Info info = collect(activity);
        // 附最近一次未捕获崩溃的摘要(CrashLog 环形落盘, 见 data/CrashLog) ——
        // 诊断文本可一键复制发给维护者, 远程取证不用再让用户 adb logcat。
        String crashSummary = CrashLog.latestSummary(activity);
        String text = info.toText();
        if (crashSummary != null) {
            text += "\n最近崩溃: " + crashSummary;
        }
        JcDialog.message(activity)
                .title("设备诊断")
                .message(text)
                .confirmButton("关闭")
                .show();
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
