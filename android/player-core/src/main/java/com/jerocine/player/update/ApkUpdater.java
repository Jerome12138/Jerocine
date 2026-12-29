package com.jerocine.player.update;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;

import androidx.annotation.RequiresApi;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import com.jerocine.shell.update.InstallPermissionNav;
import com.jerocine.shell.update.SettingsAttempt;
import com.jerocine.shell.update.SettingsJump;
import com.jerocine.shell.update.SettingsJumpOutcome;
import com.jerocine.shell.update.SettingsRoute;
import com.jerocine.shell.update.UpdateSaveFallback;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * APK 自升级的**下载与安装**（2026-12-15）。
 *
 * <p>职责只到"拿到一个校验过的 apk 文件，然后交给系统安装器"：
 * 查版本与判定在 shell-core（`UpdateDecider`），文案在 `UpdatePrompt`，弹窗装配在壳层。
 *
 * <p>三条硬约束（都是踩过的）：
 * <ol>
 *   <li><b>必须校验签名</b>：下载地址来自服务端配置，一旦被劫持就会把异签名 APK 装进来
 *       （同包名 + 不同签名 = 攻击者拿到更新通道）。同签名才允许安装 —— 这也正是
 *       Android 对 in-place 升级的硬性要求，所以不会误伤正常升级；</li>
 *   <li><b>装到 cache/updates/</b>：FileProvider 已为该目录配了 `update_apk` 路径
 *       （`res/xml/file_paths.xml`），换个目录就得同步改配置，否则 `getUriForFile` 直接抛；</li>
 *   <li><b>下载不占主线程</b>：投影仪上几十 MB 的包，主线程读流会直接卡住焦点/播放。</li>
 * </ol>
 */
public class ApkUpdater {

    /** 下载进度回调（主线程）。totalUnknown = 服务端没给 Content-Length。 */
    public interface ProgressListener {
        void onProgress(long downloaded, long total);
    }

    /** 下载结果回调（主线程）。 */
    public interface DownloadCallback {
        void onSuccess(File apk);

        /** @param message 已本地化、可直接展示的原因 */
        void onFailure(String message);

        /**
         * 下载完成但 MD5 与服务器下发的不一致（2026-12-29）：文件已删，不能拿去装。
         * 默认退回 onFailure，壳层可以单独弹一个更准确的提示。
         */
        default void onChecksumMismatch(String expected, String actual) {
            onFailure("安装包校验失败（MD5 不一致），请重试下载");
        }
    }

    private static final String TAG = "ApkUpdater";
    private static final String UPDATE_DIR = "updates";
    private static final String APK_MIME = UpdateSaveFallback.MIME;
    /** 与 AndroidManifest 里的 authorities 一致：`${applicationId}.fileprovider` */
    private static final String FILE_PROVIDER_SUFFIX = ".fileprovider";
    /** API<29 写公共 Download 目录要先要的运行时权限请求码 */
    private static final int REQ_WRITE_STORAGE = 4721;

    private final Activity activity;
    private final OkHttpClient client;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Call inFlight;

    public ApkUpdater(Activity activity) {
        this.activity = activity;
        this.client = new OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                // 读超时给足：慢网/远区下一个 40MB 包远超默认 10s
                .readTimeout(60, TimeUnit.SECONDS)
                .build();
    }

    /**
     * 系统是否允许本应用"安装未知来源应用"。
     *
     * <p>API 26+ 是**按应用授权**的（`canRequestPackageInstalls`），只声明
     * `REQUEST_INSTALL_PACKAGES` 不够；没授权就调安装器会被系统静默拦掉，
     * 用户看到的只是"点了没反应"。所以这里先问清楚，再引导去授权。
     */
    public boolean canInstallPackages() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true;
        return activity.getPackageManager().canRequestPackageInstalls();
    }

    /** 打开设置页的结果：既告诉调用方「有没有打开」，也记下每一步的失败原因（不丢弃）。 */
    public static final class SettingsJumpResult {
        /** true = 至少有一个设置页被成功拉起 */
        public final boolean opened;
        /** 成功拉起的那条路线的 key（见 InstallPermissionNav）；全失败为 null */
        public final String routeKey;
        /** 每条尝试的结论（`key: OK` 或 `key: 异常类型: 消息`），便于日志与反馈 */
        public final List<String> attempts;

        public SettingsJumpResult(boolean opened, String routeKey, List<String> attempts) {
            this.opened = opened;
            this.routeKey = routeKey;
            this.attempts = attempts;
        }
    }

    /**
     * 构造一条兜底路线的跳转 Intent（纯构造，单测可验）：
     * 按应用定权的路线带 `package:<pkg>` 数据，一律 `FLAG_ACTIVITY_NEW_TASK`。
     */
    public static Intent routeIntent(SettingsRoute route, String pkg) {
        Intent it = new Intent(route.getAction());
        if (route.getPackageScoped()) {
            it.setData(Uri.parse("package:" + pkg));
        }
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return it;
    }

    /**
     * 打开「安装未知应用」授权页 —— **多级兜底 + 失败不吞**（2026-12-27）。
     *
     * <p>为什么改了：Android TV 上没有手机那套 Settings（页面归 TvSettings 管），
     * 厂商裁剪程度又各不相同。原来只试 `ACTION_MANAGE_UNKNOWN_APP_SOURCES` 一个动作、
     * 失败再试应用详情、两层 exception 全部 `ignored`，于是在没有这些页面的电视上
     * （雷鸟/TCL 实测）用户点「去设置」得到的是**完全没反应**，连哪一步失败都看不到。
     *
     * <p>现在按 [InstallPermissionNav.routes] 逐条 startActivity（顺序即优先级），
     * 每条失败都把「异常类型 + 消息」记进 attempts 与 logcat；全失败返回 opened=false，
     * 由壳层把「打不开」明确告诉用户并给手动路径（以及非强更的「忽略此版本」出口）。
     *
     * <p>用户回来后是否自动续跑由调用方负责（[AppUpdateFlow] 在 onResume 里重查权限）。
     */
    public SettingsJumpResult openInstallPermissionSettings() {
        final String pkg = activity.getPackageName();
        final PackageManager pm = activity.getPackageManager();
        SettingsJumpOutcome outcome = SettingsJump.INSTANCE.run(
                InstallPermissionNav.INSTANCE.routesFor(),
                route -> {
                    Intent it = routeIntent(route, pkg);
                    // 2026-12-27 复审 ③：resolveActivity 可能**假阴性**（API 30+ 包可见性过滤、
                    // 厂商 ROM 只认显式 intent），以前探活为 null 就直接判死跳过这一级 ——
                    // 有页面却被跳过。现在 null 只记一条日志，仍 startActivity；真起不来
                    // （ActivityNotFoundException 等）由 SettingsJump 记进 attempts 再走下一条。
                    if (pm.resolveActivity(it, PackageManager.MATCH_DEFAULT_ONLY) == null) {
                        Log.i(TAG, "探活为空仍尝试 startActivity route=" + route.getKey()
                                + " action=" + route.getAction());
                    }
                    activity.startActivity(it);
                    return kotlin.Unit.INSTANCE;
                });
        List<String> attempts = new ArrayList<>();
        for (SettingsAttempt a : outcome.getAttempts()) {
            attempts.add(a.getKey() + ": " + (a.getOk() ? "OK" : a.getError()));
            if (!a.getOk()) {
                Log.w(TAG, "打开设置失败 route=" + a.getKey() + " reason=" + a.getError());
            }
        }
        if (!outcome.getOpened()) {
            Log.w(TAG, "所有安装权限设置入口都打不开: " + attempts);
        } else if (attempts.size() > 1) {
            Log.i(TAG, "设置页已打开 route=" + outcome.getOpenedKey() + "（此前失败: " + attempts + "）");
        }
        return new SettingsJumpResult(outcome.getOpened(), outcome.getOpenedKey(), attempts);
    }

    /**
     * 下载到 `cache/updates/Jerocine-<versionName>.apk`，完成后**先验签再回调成功**。
     *
     * <p>同名包会被覆盖（先下到 `.part` 再改名），避免中途取消留下半个 apk 被误装。
     */
    public void download(
            final String url,
            final String versionName,
            final String md5,
            final ProgressListener progress,
            final DownloadCallback callback) {
        cancel();
        // 服务端下发的期望 MD5（小写）；空 = 老服务端/老记录 → 跳过这道校验
        final String wantMd5 = md5 == null ? "" : md5.trim().toLowerCase();
        final File dir = new File(activity.getCacheDir(), UPDATE_DIR);
        if (!dir.exists() && !dir.mkdirs()) {
            callback.onFailure("无法创建下载目录");
            return;
        }
        // 清旧包：避免多版本堆在 cache 里（系统空间紧张时正是要更新的场景）
        File[] olds = dir.listFiles();
        if (olds != null) {
            for (File f : olds) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
        final File part = new File(dir, "download.part");
        final File dst = new File(dir, com.jerocine.shell.update.UpdateNaming.INSTANCE.apkFileName(versionName));

        Request req = new Request.Builder().url(absoluteUrl(url)).build();
        inFlight = client.newCall(req);
        inFlight.enqueue(new okhttp3.Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                if (call.isCanceled()) return;
                main.post(() -> callback.onFailure("下载失败：" + readable(e.getMessage())));
            }

            @Override
            public void onResponse(Call call, Response response) {
                try {
                    if (!response.isSuccessful() || response.body() == null) {
                        final String msg = "下载失败：HTTP " + response.code();
                        main.post(() -> callback.onFailure(msg));
                        return;
                    }
                    final long total = response.body().contentLength(); // -1 = 未知
                    InputStream in = response.body().byteStream();
                    FileOutputStream out = new FileOutputStream(part);
                    try {
                        byte[] buf = new byte[16 * 1024];
                        long done = 0;
                        int n;
                        long lastEmit = 0;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                            done += n;
                            // 节流到 ~200ms：每个 16KB 包都回调会让主线程一直排队刷 UI
                            long now = System.currentTimeMillis();
                            if (now - lastEmit >= 200) {
                                lastEmit = now;
                                final long d = done;
                                main.post(() -> progress.onProgress(d, Math.max(total, 0)));
                            }
                        }
                        out.flush();
                    } finally {
                        try { out.close(); } catch (Exception ignored) {}
                        try { in.close(); } catch (Exception ignored) {}
                    }
                    if (call.isCanceled()) return;
                    // 改名只在完整下载后进行：中途失败留下的是 .part，不会被当成可装包
                    if (!part.renameTo(dst)) {
                        main.post(() -> callback.onFailure("保存安装包失败"));
                        return;
                    }
                    main.post(() -> {
                        // 下载后校验 MD5（2026-12-29 用户）：不只看缓存包 —— 新下的包也要对得上，
                        // 对不上就删掉并报错（下载不完整/被中间页篡改），绝不拿去装。
                        if (!wantMd5.isEmpty()) {
                            String gotMd5 = fileMd5Hex(dst);
                            if (!wantMd5.equals(gotMd5)) {
                                Log.w(TAG, "安装包 MD5 校验失败: 期望=" + wantMd5 + " 实际=" + gotMd5);
                                //noinspection ResultOfMethodCallIgnored
                                dst.delete();
                                callback.onChecksumMismatch(wantMd5, gotMd5 == null ? "" : gotMd5);
                                return;
                            }
                        }
                        if (!verifySameSigner(dst)) {
                            //noinspection ResultOfMethodCallIgnored
                            dst.delete();
                            callback.onFailure("更新包签名校验失败，已拒绝安装");
                            return;
                        }
                        callback.onSuccess(dst);
                    });
                } catch (Exception e) {
                    main.post(() -> callback.onFailure("下载失败：" + readable(e.getMessage())));
                } finally {
                    try { response.close(); } catch (Exception ignored) {}
                }
            }
        });
    }

    /**
     * 把服务端给的地址补成**绝对 URL**（2026-12-15）。
     *
     * <p>服务端已经会做一次绝对化（`absolutizeAPK`），这里再兜一层的原因：客户端可能连的是
     * 另一个部署（自建站点、改了 BLOB_BASE_URL 的实例），基址形态不可控。而 OkHttp 对相对
     * URL **直接抛 IllegalArgumentException** —— 表现为"点了立即更新没反应"，且不是网络错误，
     * 非常难查。两层都做，任一层生效即可。
     *
     * <p>相对路径的语义：以本站站点地址（`serverBase`，用户可在设置里改）为基准。
     */
    private String absoluteUrl(String raw) {
        if (raw == null) return "";
        String u = raw.trim();
        if (u.isEmpty() || u.contains("://")) return u;
        String base = "";
        try {
            base = com.jerocine.shell.data.ServiceLocator.INSTANCE.getServerBase();
        } catch (Throwable ignored) {
            // 未初始化（极小概率：深链直接拉起）→ 原样返回，让失败走明确的错误提示
        }
        if (base == null || base.trim().isEmpty()) return u;
        base = base.trim();
        if (!base.contains("://")) base = "https://" + base;
        if (u.startsWith("/")) return base.replaceAll("/+$", "") + u;
        return base.replaceAll("/+$", "") + "/" + u;
    }

    public void cancel() {
        if (inFlight != null) {
            inFlight.cancel();
            inFlight = null;
        }
    }

    /** 拉起安装器的结果：哪个入口成功 + 每条失败原因（不吞）。 */
    public static final class InstallLaunchResult {
        /** true = 系统安装器已启动 */
        public final boolean started;
        /** 成功的入口（"view" / "install_package"）；全失败为 null */
        public final String route;
        /** 每条尝试的结论（`route: OK` 或 `route: 原因`），可进日志 */
        public final List<String> attempts;

        public InstallLaunchResult(boolean started, String route, List<String> attempts) {
            this.started = started;
            this.route = route;
            this.attempts = attempts;
        }
    }

    /**
     * 交给安装器的地址形态：**API<24 用 file://**（2026-12-29，坚果投影仪 Android 6 实测）。
     *
     * <p>原因：`content://` 会落到厂商安装器的 `InstallStaging`，它把包拷进自己的私有目录
     * （`/data/user/0/<installer>/no_backup/packageXXX.apk`），系统 `defcontainer`（uid u0a3）
     * 读不到 → `Permission denied` → `INSTALL_FAILED_INVALID_APK`（returnCode -2）。
     * 而 `file:` 直连 `PackageInstallerActivity`（不走 staging），defcontainer 直接按路径读，
     * 实测能装上。API 24+ 不允许 file://（FileUriExposedException），仍用 FileProvider。
     */
    public static boolean useFileUriForInstaller(int sdkInt) {
        return sdkInt < Build.VERSION_CODES.N;
    }

    /** 实例接缝：单测可覆写固定到「API<24」分支（离线测试环境没有 Android 6 的 Robolectric jar）。 */
    protected boolean useFileUriForInstaller() {
        return useFileUriForInstaller(Build.VERSION.SDK_INT);
    }

    /** 安装器 Intent 的形状（抽成静态方法便于单测）：data+type、NEW_TASK、读授权、clipData。 */
    @SuppressWarnings("deprecation")
    public static Intent installIntent(String action, Uri uri) {
        Intent it = new Intent(action);
        it.setDataAndType(uri, APK_MIME);
        it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        // clipData 里也带一份 uri：部分 ROM 的安装器/文件管理器只认 clipData 里的读授权
        it.setClipData(ClipData.newRawUri("apk", uri));
        return it;
    }

    /**
     * 启动系统安装器（2026-12-27 改为**主路径**：下载完先直接拉安装器，不再先卡授权弹窗）。
     *
     * <p>两级兜底：先 `ACTION_VIEW + package-archive`（现代系统安装器主入口），
     * 拉不起再试旧的 `ACTION_INSTALL_PACKAGE`（部分老 TV 只注册了这一个）。
     * 每级**先 resolveActivity 探活**再 startActivity，失败记「route: 原因」到返回值与 logcat，绝不静默。
     *
     * <p>注：这里**不检查** `canRequestPackageInstalls()` —— 有机型假阴性（明明给了却返回 false），
     * 所以授权只作提示（壳层看 [canInstallPackages] 决定是否给 toast），不当闸门。
     */
    public InstallLaunchResult install(File apk) {
        if (useFileUriForInstaller()) {
            // 缓存目录是 0700、包是 0600 —— 不给权限 file:// 别人（安装器 / defcontainer）也读不了
            makeReadableForInstaller(apk);
            return launchInstaller(Uri.fromFile(apk));
        }
        Uri uri;
        try {
            uri = FileProvider.getUriForFile(
                    activity, activity.getPackageName() + FILE_PROVIDER_SUFFIX, apk);
        } catch (Exception e) {
            Log.w(TAG, "生成安装包 URI 失败", e);
            List<String> attempts = new ArrayList<>();
            attempts.add("uri: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            return new InstallLaunchResult(false, null, attempts);
        }
        return launchInstaller(uri);
    }

    /** API<24 的 file:// 路线：目录给「可穿越」（o+x）、包给「可读」（o+r）；不给目录读权限（别人列不出内容）。 */
    private static void makeReadableForInstaller(File apk) {
        File dir = apk.getParentFile();
        if (dir != null) {
            //noinspection ResultOfMethodCallIgnored
            dir.setExecutable(true, false);
        }
        //noinspection ResultOfMethodCallIgnored
        apk.setReadable(true, false);
    }

    /**
     * 同版本「已下载且验签通过」的缓存包（2026-12-29）：安装失败后重试时用它跳过重新下载。
     *
     * <p>要同时满足：文件在、包名一致、**versionCode 等于目标版本**（文件名只带 versionName，
     * 同名不同构建号的包不能拿来装）、签名与已装一致。任一不满足返回 null（调用方走下载）。
     */
    @SuppressWarnings("deprecation")
    public File cachedApk(String versionName, long versionCode, String md5) {
        File f = new File(new File(activity.getCacheDir(), UPDATE_DIR),
                com.jerocine.shell.update.UpdateNaming.INSTANCE.apkFileName(versionName));
        if (!f.isFile() || f.length() <= 0) return null;
        // md5 校验（2026-12-29 用户：复用已下载的包要看 md5）：接口下发了 md5 就必须一致。
        // 空 = 老服务端/老记录 → 跳过这道，退回版本号 + 签名校验。
        if (!md5Matches(f, md5)) return null;
        PackageManager pm = activity.getPackageManager();
        PackageInfo ai = pm.getPackageArchiveInfo(f.getAbsolutePath(), 0);
        if (ai == null || !activity.getPackageName().equals(ai.packageName)) return null;
        long code;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            code = ai.getLongVersionCode();
        } else {
            code = ai.versionCode;
        }
        if (code != versionCode) return null;
        return verifySameSigner(f) ? f : null;
    }

    /**
     * 期望 MD5（空/缺省 = 不校验）与文件实际 MD5 是否一致（大小写不敏感）。
     * 缓存包复用与下载后校验共用的唯一口径。
     */
    public static boolean md5Matches(File f, String wantMd5) {
        String want = wantMd5 == null ? "" : wantMd5.trim().toLowerCase();
        if (want.isEmpty()) return true;
        return want.equals(fileMd5Hex(f));
    }

    /** 文件 MD5，小写 32 位十六进制；读失败返回 null（调用方按「不通过」处理）。 */
    public static String fileMd5Hex(File f) {
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            byte[] dig = md.digest();
            StringBuilder sb = new StringBuilder(dig.length * 2);
            for (byte b : dig) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** 用保存后的公共 URI 再发一次安装器（「尝试打开安装包」按钮用）。 */
    public InstallLaunchResult openSavedPackage(String uriString) {
        List<String> attempts = new ArrayList<>();
        if (uriString == null || uriString.trim().isEmpty()) {
            attempts.add("uri: 空地址");
            return new InstallLaunchResult(false, null, attempts);
        }
        try {
            return launchInstaller(Uri.parse(uriString));
        } catch (Exception e) {
            attempts.add("uri: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            return new InstallLaunchResult(false, null, attempts);
        }
    }

    private InstallLaunchResult launchInstaller(Uri uri) {
        List<String> attempts = new ArrayList<>();
        String[][] routes = {
                {"view", Intent.ACTION_VIEW},
                {"install_package", Intent.ACTION_INSTALL_PACKAGE},
        };
        PackageManager pm = activity.getPackageManager();
        for (String[] r : routes) {
            String key = r[0];
            Intent it = installIntent(r[1], uri);
            try {
                // 2026-12-27 复审 ③：探活为空不代表真起不来（包可见性过滤 / 厂商 ROM 只认显式 intent）→
                // 不再 continue，照试 startActivity；真抛 ActivityNotFoundException 才算这条路没戏。
                if (pm.resolveActivity(it, PackageManager.MATCH_DEFAULT_ONLY) == null) {
                    Log.i(TAG, "安装器探活为空仍尝试 startActivity route=" + key);
                }
                activity.startActivity(it);
                attempts.add(key + ": OK");
                Log.i(TAG, "已拉起系统安装器 route=" + key);
                return new InstallLaunchResult(true, key, attempts);
            } catch (Exception e) {
                attempts.add(key + ": " + e.getClass().getSimpleName() + ": " + e.getMessage());
                Log.w(TAG, "拉起安装器失败 route=" + key, e);
            }
        }
        Log.w(TAG, "所有安装器入口都拉不起: " + attempts);
        return new InstallLaunchResult(false, null, attempts);
    }

    // ---- 兜底：把安装包落到用户找得到的地方（2026-12-27 用户点名要的） ----

    /** 保存到公共「下载/Jerocine」的结果。ok=false 时 [reason] 已本地化可直接展示。 */
    public static final class SaveResult {
        public final boolean ok;
        /** 保存后的 public URI（`content://...`），可再交给 [openSavedPackage]；失败为 null */
        public final String uri;
        public final String reason;
        /** true = 用户在保存途中点了「取消保存」（协作式叫停，不是失败，不弹失败框） */
        public final boolean cancelled;

        public SaveResult(boolean ok, String uri, String reason) {
            this(ok, uri, reason, false);
        }

        public SaveResult(boolean ok, String uri, String reason, boolean cancelled) {
            this.ok = ok;
            this.uri = uri;
            this.reason = reason;
            this.cancelled = cancelled;
        }
    }

    /** 协作式取消信号：长 I/O 循环每块查一次，用户点「取消保存」后停手并清掉半截文件。 */
    public interface CancelSignal {
        boolean cancelled();
    }

    /** 取消信号触发的协作式中止（不是失败 —— 调用方据此不弹失败框）。 */
    private static final class CancelledException extends IOException {
        CancelledException() {
            super("save cancelled");
        }
    }

    /**
     * 把已下载并验签过的安装包保存到**用户可见的公共下载目录**（`下载/Jerocine`）。
     *
     * <p>策略由 [UpdateSaveFallback.planFor]（纯函数，已单测）按 API 级别决定：
     * API 29+ 走 `MediaStore.Downloads`（不需要任何权限）；API<29 写公共 `Download/Jerocine`
     * （需要 `WRITE_EXTERNAL_STORAGE`，没给就发起请求并要求重试）。
     * **不放 `Android/data/<包名>/`**：Android 11+ 文件管理器看不到那里，用户等于找不到。
     *
     * <p>写文件是 I/O，调用方在下载回调里（已回主线程）调 —— 包是几十 MB，这里同步写一次
     * （与 [install] 同处一个回调、用户正等结果），不额外起线程；单次几十 MB 的写盘 < 1s 量级。
     */
    public SaveResult saveToPublicDownloads(File apk, String displayName) {
        return saveToPublicDownloads(apk, displayName, null);
    }

    /**
     * 同 [saveToPublicDownloads(File, String)]，多一个**协作式取消信号**（2026-12-27 复审 ⑥）：
     * 保存进度弹窗可取消，点取消后复制循环在下一块停下并清掉未完成的临时文件。
     */
    public SaveResult saveToPublicDownloads(File apk, String displayName, CancelSignal cancel) {
        String name = UpdateSaveFallback.INSTANCE.displayName(displayName);
        UpdateSaveFallback.Plan plan = UpdateSaveFallback.INSTANCE.planFor(Build.VERSION.SDK_INT);
        // 显式 SDK 判断与 plan 的结论同时成立才走 MediaStore（NewApi lint 认的是 Build.VERSION 判断）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                && plan.getStrategy() == UpdateSaveFallback.Strategy.MEDIA_STORE) {
            return saveViaMediaStore(apk, name, plan, cancel);
        }
        return saveViaLegacyDir(apk, name, cancel);
    }

    /**
     * 删掉公共下载目录里**同名同目录**的旧条目（2026-12-27 复审 ⑤）。
     *
     * <p>为什么必须：MediaStore 插入同名文件**不报错、自动改名**成 `xxx (1).apk` →
     * 用户保存两次，「下载/Jerocine」里就躺着两份一模一样的包。先删再插，保存完只有一份。
     * 查询/删除本应用自己插入的条目不需要任何权限；查询失败只记日志、不挡本次保存
     * （顶多多一份旧文件，不能让「保存」整体失败）。
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private void deleteSameNameDownloads(String name, String relativeDir) {
        Uri coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        try (Cursor c = activity.getContentResolver().query(
                coll,
                new String[]{MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME,
                        MediaStore.Downloads.RELATIVE_PATH},
                MediaStore.Downloads.DISPLAY_NAME + "=?",
                new String[]{name},
                null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                long id = c.getLong(0);
                String dn = c.getString(1);
                String rel = c.getString(2);
                if (!UpdateSaveFallback.INSTANCE.isSameSaveTarget(dn, rel, name, relativeDir)) continue;
                try {
                    activity.getContentResolver().delete(ContentUris.withAppendedId(coll, id), null, null);
                    Log.i(TAG, "删除同名旧安装包 id=" + id);
                } catch (Exception e) {
                    Log.w(TAG, "删除同名旧安装包失败 id=" + id, e);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "查询同名旧安装包失败", e);
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private SaveResult saveViaMediaStore(File apk, String name, UpdateSaveFallback.Plan plan, CancelSignal cancel) {
        // 2026-12-27 复审 ⑤：同名同目录旧条目先删，避免堆出「xxx (1).apk」多份。
        deleteSameNameDownloads(name, plan.getRelativeDir());
        ContentValues v = new ContentValues();
        v.put(MediaStore.Downloads.DISPLAY_NAME, name);
        v.put(MediaStore.Downloads.MIME_TYPE, APK_MIME);
        v.put(MediaStore.Downloads.RELATIVE_PATH, plan.getRelativeDir());
        v.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri item = null;
        try {
            item = activity.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (item == null) {
                return new SaveResult(false, null, "系统没有返回保存位置（MediaStore 插入失败）");
            }
            try (OutputStream os = activity.getContentResolver().openOutputStream(item)) {
                if (os == null) throw new IOException("打开保存位置失败");
                copyTo(apk, os, cancel);
            } catch (CancelledException e) {
                // 用户取消（2026-12-27 复审 ⑥）：删掉不可见的 pending 条目 —— 公共目录里连半截都不留
                try { activity.getContentResolver().delete(item, null, null); } catch (Exception ignored) {}
                Log.i(TAG, "保存已取消（MediaStore pending 已清）");
                return new SaveResult(false, null, "已取消保存", true);
            } catch (Exception e) {
                // 失败：删掉不可见的 pending 条目，否则占着空间且文件管理器里看不到、用户清不掉
                try { activity.getContentResolver().delete(item, null, null); } catch (Exception ignored) {}
                Log.w(TAG, "写入公共下载目录失败（MediaStore）", e);
                return new SaveResult(false, null, "写入下载目录失败：" + readable(e.getMessage()));
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            activity.getContentResolver().update(item, done, null, null);
            Log.i(TAG, "安装包已保存到公共下载目录 uri=" + item);
            return new SaveResult(true, item.toString(), null);
        } catch (Exception e) {
            Log.w(TAG, "保存到公共下载目录失败（MediaStore）", e);
            return new SaveResult(false, null, "保存到下载目录失败：" + readable(e.getMessage()));
        }
    }

    @SuppressWarnings("deprecation")
    private SaveResult saveViaLegacyDir(File apk, String name, CancelSignal cancel) {
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                // 权限请求必须在主线程发起（2026-12-27 复审 ②）：Activity.requestPermissions 内部
                // 走 startActivityForResult，而本方法在「保存安装包」的后台线程上被调用 —— 不能
                // 直接调，post 回主线程再请求。
                main.post(() -> {
                    try {
                        activity.requestPermissions(
                                new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_WRITE_STORAGE);
                    } catch (Exception e) {
                        Log.w(TAG, "请求存储权限失败", e);
                    }
                });
            }
            return new SaveResult(false, null, "需要存储权限：请在系统弹窗里点「允许」后再点重试保存");
        }
        File pub = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        File dir = new File(pub, UpdateSaveFallback.DIR_NAME);
        File dst = new File(dir, name);
        File part = new File(dir, name + ".part");
        try {
            if (!dir.exists() && !dir.mkdirs()) {
                return new SaveResult(false, null, "无法创建目录 " + dir.getAbsolutePath());
            }
            // 2026-12-27 复审 ⑤⑥：先写同目录的 `.part` 临时文件（同名的目标是覆写 → 只留一份），
            // 写完再改名；中途取消就删 `.part`，公共目录里不会留下半截 apk。
            try {
                try (InputStream in = new FileInputStream(apk); OutputStream out = new FileOutputStream(part)) {
                    copyTo(in, out, cancel);
                }
                if (cancel != null && cancel.cancelled()) throw new CancelledException();
                if (!part.renameTo(dst)) {
                    // 个别文件系统 renameTo 不覆盖既有文件：先删旧目标再改名
                    if (dst.exists() && !dst.delete()) {
                        throw new IOException("同名旧安装包删不掉 " + dst.getAbsolutePath());
                    }
                    if (!part.renameTo(dst)) throw new IOException("改名失败 " + dst.getAbsolutePath());
                }
            } catch (CancelledException e) {
                //noinspection ResultOfMethodCallIgnored
                part.delete();
                Log.i(TAG, "保存已取消（legacy .part 已清）");
                return new SaveResult(false, null, "已取消保存", true);
            } catch (Exception e) {
                //noinspection ResultOfMethodCallIgnored
                part.delete();
                throw e;
            }
            // API<24 用 file://（同 install() 的原因：content:// 会走厂商安装器的 InstallStaging，
            // 它的私有目录拷贝在坚果投影仪上 defcontainer 读不了）；API 24+ 用 file:// 会抛
            // FileUriExposedException，仍用 FileProvider URI。
            Uri uri = useFileUriForInstaller(Build.VERSION.SDK_INT)
                    ? Uri.fromFile(dst)
                    : FileProvider.getUriForFile(activity, activity.getPackageName() + FILE_PROVIDER_SUFFIX, dst);
            Log.i(TAG, "安装包已保存到公共下载目录 " + dst.getAbsolutePath());
            return new SaveResult(true, uri.toString(), null);
        } catch (Exception e) {
            Log.w(TAG, "保存到公共下载目录失败（legacy）", e);
            return new SaveResult(false, null, "保存到下载目录失败：" + readable(e.getMessage()));
        }
    }

    private static void copyTo(File src, OutputStream out, CancelSignal cancel) throws IOException {
        try (InputStream in = new FileInputStream(src)) {
            copyTo(in, out, cancel);
        }
    }

    private static void copyTo(InputStream in, OutputStream out, CancelSignal cancel) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (cancel != null && cancel.cancelled()) throw new CancelledException();
            out.write(buf, 0, n);
        }
        if (cancel != null && cancel.cancelled()) throw new CancelledException();
        out.flush();
    }

    /**
     * 下载包与已安装应用是否同一签名证书。
     *
     * <p>任何异常一律视为**不通过**（读不到签名 = 不可信），宁可让用户重试也不用可疑包。
     */
    @SuppressWarnings("deprecation")
    public boolean verifySameSigner(File apk) {
        try {
            PackageManager pm = activity.getPackageManager();
            String pkg = activity.getPackageName();
            byte[] installed;
            byte[] downloaded;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageInfo cur = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES);
                PackageInfo dl = pm.getPackageArchiveInfo(apk.getAbsolutePath(),
                        PackageManager.GET_SIGNING_CERTIFICATES);
                if (cur == null || dl == null || cur.signingInfo == null || dl.signingInfo == null) {
                    return false;
                }
                installed = firstSigDigest(cur.signingInfo.getApkContentsSigners());
                downloaded = firstSigDigest(dl.signingInfo.getApkContentsSigners());
            } else {
                PackageInfo cur = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES);
                PackageInfo dl = pm.getPackageArchiveInfo(apk.getAbsolutePath(),
                        PackageManager.GET_SIGNATURES);
                if (cur == null || dl == null) return false;
                installed = firstSigDigest(cur.signatures);
                downloaded = firstSigDigest(dl.signatures);
            }
            if (installed == null || downloaded == null) return false;
            return MessageDigest.isEqual(installed, downloaded);
        } catch (Exception e) {
            return false;
        }
    }

    private static byte[] firstSigDigest(android.content.pm.Signature[] sigs) {
        if (sigs == null || sigs.length == 0) return null;
        try {
            return MessageDigest.getInstance("SHA-256").digest(sigs[0].toByteArray());
        } catch (Exception e) {
            return null;
        }
    }

    private static String readable(String msg) {
        return msg == null || msg.isEmpty() ? "网络异常" : msg;
    }
}