package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 播放载荷落文件（PlayerPayloadStore）—— 2026-12-18 投影仪闪退事故的防回归。
 *
 * 事故：影片 155858 = 24 源 × 2146 集 ⇒ sources_json 627 KB 直接塞 Intent extras
 * → Binder 事务上限（~512 KB）→ TransactionTooLargeException → 每次播放闪退。
 * 修法：超阈值（INLINE_LIMIT）的载荷写文件，Intent 只带路径。
 */
public class PlayerPayloadStoreTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void shouldSpill_boundary() {
        assertFalse(PlayerPayloadStore.shouldSpill(null));
        assertFalse(PlayerPayloadStore.shouldSpill(""));
        assertFalse(PlayerPayloadStore.shouldSpill("x".repeat(PlayerPayloadStore.INLINE_LIMIT)));
        assertTrue(PlayerPayloadStore.shouldSpill("x".repeat(PlayerPayloadStore.INLINE_LIMIT + 1)));
    }

    @Test
    public void spillToDir_then_readFile_roundTrip() throws Exception {
        // 含中文/引号的真实载荷形态（UTF-8）
        String json = "{\"url\":\"https://v.example.com/a.m3u8\",\"title\":\"片名 · 第1集\"}";
        String path = PlayerPayloadStore.spillToDir(tmp.getRoot(), json);
        assertNotNull(path);
        assertTrue(new File(path).exists());
        assertEquals(json, PlayerPayloadStore.readFile(path));
    }

    @Test
    public void spillToDir_eachCallGetsUniqueFile() {
        String p1 = PlayerPayloadStore.spillToDir(tmp.getRoot(), "a");
        String p2 = PlayerPayloadStore.spillToDir(tmp.getRoot(), "b");
        assertNotNull(p1);
        assertNotNull(p2);
        assertFalse("两次 spill 应写不同文件（防跨会话串数据）", p1.equals(p2));
    }

    @Test
    public void spillToDir_cleansStalePayloadsOnly() throws Exception {
        File dir = tmp.getRoot();
        File old = new File(dir, "player_payload_old.json");
        try (FileOutputStream o = new FileOutputStream(old)) {
            o.write("old".getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(old.setLastModified(System.currentTimeMillis() - 25L * 3600 * 1000));
        File other = new File(dir, "other_file.txt");
        try (FileOutputStream o = new FileOutputStream(other)) {
            o.write("keep".getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(other.setLastModified(System.currentTimeMillis() - 25L * 3600 * 1000));

        String path = PlayerPayloadStore.spillToDir(dir, "new");
        assertNotNull(path);
        assertFalse("24h 前的旧载荷应被清理", old.exists());
        assertTrue("非载荷前缀的文件不能动", other.exists());
        assertTrue(new File(path).exists());
    }

    @Test
    public void spillToDir_nullArgs_returnNull() {
        assertNull(PlayerPayloadStore.spillToDir(null, "x"));
        assertNull(PlayerPayloadStore.spillToDir(tmp.getRoot(), null));
    }

    @Test
    public void readFile_missing_returnsNull() {
        assertNull(PlayerPayloadStore.readFile(new File(tmp.getRoot(), "nope.json").getAbsolutePath()));
    }
}