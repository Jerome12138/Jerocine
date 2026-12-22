package com.jerocine.player;

import android.content.Context;
import android.content.Intent;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * 播放载荷（sources_json）传递 —— 大载荷落文件，Intent 只带路径。
 *
 * <p>背景（2026-12-18 投影仪实测）：影片 155858 = 24 源 × 2146 集 ⇒ sources_json 627 KB，
 * 走 startActivity 的 Intent extras 会撞 Binder 事务上限（约 512 KB）：
 * <pre>
 *   TransactionTooLargeException: data parcel size 627760 bytes
 *   → "Exception when starting activity" → 系统反复重试 → "error during init" kill 进程
 * </pre>
 * 用户看到的就是「每次播放都闪退」。
 *
 * <p>约定：小载荷（≤ {@link #INLINE_LIMIT} 字符）仍走 {@link PlayerActivity#EXTRA_SOURCES_JSON}
 * （旧契约不变，老调用方不受影响）；大载荷写 cacheDir 的唯一临时文件，Intent 只放
 * {@link #EXTRA_SOURCES_PATH}。读取统一用 {@link #load(Intent)}：优先 extras、其次按路径读文件。
 */
public final class PlayerPayloadStore {

    /** Intent 携带 sources_json 文件绝对路径的 key（大载荷时用）。 */
    public static final String EXTRA_SOURCES_PATH = "sources_path";

    /** 超过此字符数就不走 Intent extras（Binder 事务约 512KB 上限，取 32KB 留足余量）。 */
    public static final int INLINE_LIMIT = 32 * 1024;

    private static final String PREFIX = "player_payload_";

    private PlayerPayloadStore() {}

    /** 该载荷是否应落文件（超阈值）。 */
    public static boolean shouldSpill(String sourcesJson) {
        return sourcesJson != null && sourcesJson.length() > INLINE_LIMIT;
    }

    /** 写进 cacheDir 唯一临时文件，返回绝对路径；失败返回 null。 */
    public static String spill(Context ctx, String sourcesJson) {
        if (ctx == null || sourcesJson == null) return null;
        try {
            File dir = ctx.getApplicationContext().getCacheDir();
            return spillToDir(dir, sourcesJson);
        } catch (Exception e) {
            return null;
        }
    }

    /** spill 的核心（纯文件 IO，JVM 可测）。 */
    static String spillToDir(File dir, String sourcesJson) {
        if (dir == null || sourcesJson == null) return null;
        FileOutputStream out = null;
        try {
            if (!dir.exists()) dir.mkdirs();
            File f = File.createTempFile(PREFIX, ".json", dir);
            out = new FileOutputStream(f);
            out.write(sourcesJson.getBytes("UTF-8"));
            out.flush();
            cleanupOld(dir, f);
            return f.getAbsolutePath();
        } catch (Exception e) {
            return null;
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Exception ignore) {
                }
            }
        }
    }

    /** 清理同前缀的陈旧临时文件（保留 keep；只删 24h 前）—— 防止 cacheDir 越积越多。 */
    private static void cleanupOld(File dir, File keep) {
        try {
            File[] fs = dir.listFiles();
            if (fs == null) return;
            long cutoff = System.currentTimeMillis() - 24L * 3600 * 1000;
            for (File f : fs) {
                if (f == keep) continue;
                if (!f.getName().startsWith(PREFIX)) continue;
                if (f.lastModified() < cutoff) f.delete();
            }
        } catch (Exception ignore) {
        }
    }

    /**
     * 读 sources_json：优先 Intent extras（小载荷/旧调用方），否则按 EXTRA_SOURCES_PATH 读文件。
     * 读不到返回 null（调用方按「无载荷」走既有兼容分支）。
     */
    public static String load(Intent intent) {
        if (intent == null) return null;
        String inline = intent.getStringExtra(PlayerActivity.EXTRA_SOURCES_JSON);
        if (inline != null && !inline.isEmpty()) return inline;
        String path = intent.getStringExtra(EXTRA_SOURCES_PATH);
        if (path == null || path.isEmpty()) return null;
        return readFile(path);
    }

    static String readFile(String path) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(path);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignore) {
                }
            }
        }
    }

    /**
     * 把 sourcesJson 放进 Intent：小载荷直接 putExtra(EXTRA_SOURCES_JSON)，
     * 大载荷 spill 后 putExtra(EXTRA_SOURCES_PATH)。spill 失败则退回 extras（宁可走老路）。
     */
    public static void putInto(Intent intent, Context ctx, String sourcesJson) {
        if (intent == null || sourcesJson == null || sourcesJson.isEmpty()) return;
        if (shouldSpill(sourcesJson)) {
            String p = spill(ctx, sourcesJson);
            if (p != null) {
                intent.putExtra(EXTRA_SOURCES_PATH, p);
                return;
            }
        }
        intent.putExtra(PlayerActivity.EXTRA_SOURCES_JSON, sourcesJson);
    }
}