package com.jerocine.player.update;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.core.content.FileProvider;

import com.jerocine.shell.update.InstallPermissionNav;
import com.jerocine.shell.update.SettingsAttempt;
import com.jerocine.shell.update.SettingsJump;
import com.jerocine.shell.update.SettingsJumpOutcome;
import com.jerocine.shell.update.SettingsRoute;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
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
public final class ApkUpdater {

    /** 下载进度回调（主线程）。totalUnknown = 服务端没给 Content-Length。 */
    public interface ProgressListener {
        void onProgress(long downloaded, long total);
    }

    /** 下载结果回调（主线程）。 */
    public interface DownloadCallback {
        void onSuccess(File apk);

        /** @param message 已本地化、可直接展示的原因 */
        void onFailure(String message);
    }

    private static final String TAG = "ApkUpdater";
    private static final String UPDATE_DIR = "updates";
    private static final String APK_MIME = "application/vnd.android.package-archive";
    /** 与 AndroidManifest 里的 authorities 一致：`${applicationId}.fileprovider` */
    private static final String FILE_PROVIDER_SUFFIX = ".fileprovider";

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

        SettingsJumpResult(boolean opened, String routeKey, List<String> attempts) {
            this.opened = opened;
            this.routeKey = routeKey;
            this.attempts = attempts;
        }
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

    public SettingsJumpResult openInstallPermissionSettings() {
        final String pkg = activity.getPackageName();
        SettingsJumpOutcome outcome = SettingsJump.INSTANCE.run(
                InstallPermissionNav.INSTANCE.routesFor(),
                route -> {
                    activity.startActivity(routeIntent(route, pkg));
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
            final ProgressListener progress,
            final DownloadCallback callback) {
        cancel();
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

    /**
     * 启动系统安装器。调用前应已确认 [canInstallPackages]（否则系统会静默拦住）。
     *
     * <p>两级兜底（2026-12-27）：先 `ACTION_VIEW + package-archive`（现代系统安装器主入口），
     * 拉不起再试旧的 `ACTION_INSTALL_PACKAGE`（部分老 TV 只注册了这一个）。
     * 失败原因一律记 logcat —— 原先是 `catch (Exception e) { return false; }`，
     * 用户只看到一句「启动安装失败」却查不到为什么。
     */
    @SuppressWarnings("deprecation")
    public boolean install(File apk) {
        Uri uri;
        try {
            uri = FileProvider.getUriForFile(
                    activity, activity.getPackageName() + FILE_PROVIDER_SUFFIX, apk);
        } catch (Exception e) {
            Log.w(TAG, "生成安装包 URI 失败", e);
            return false;
        }
        try {
            Intent it = new Intent(Intent.ACTION_VIEW);
            it.setDataAndType(uri, APK_MIME);
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(it);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "ACTION_VIEW 拉起安装器失败，退 ACTION_INSTALL_PACKAGE", e);
        }
        try {
            Intent it = new Intent(Intent.ACTION_INSTALL_PACKAGE);
            it.setDataAndType(uri, APK_MIME);
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(it);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "ACTION_INSTALL_PACKAGE 也拉不起安装器", e);
            return false;
        }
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