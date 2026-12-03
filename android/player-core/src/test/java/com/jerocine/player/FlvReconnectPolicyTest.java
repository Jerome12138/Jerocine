package com.jerocine.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.PlaybackException;

import org.junit.Test;

/**
 * FlvReconnectPolicy 单测：断连判定 / 解析失败判定 / 退避表 / 限次闸门。
 *
 * <p>这些规则直接决定「黑屏不动」还是「自动续上」，一旦放宽就会变成无限重连烧流量，
 * 一旦收紧就会在上游正常抖动时永久黑屏 —— 两头都得钉住。
 */
public class FlvReconnectPolicyTest {

    /**
     * 与 media3 的 {@code androidx.media3.extractor.ParserException} 同名同形
     * （判定按 getSimpleName() 匹配，这里用同名替身即可，不必引入 extractor 模块）。
     */
    private static final class ParserException extends Exception {
        ParserException(String msg) { super(msg); }
    }

    // ===== 断连判定 =====

    @Test
    public void ioUnspecified_isDisconnect() {
        assertTrue(FlvReconnectPolicy.isLiveDisconnect(
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED, null));
    }

    @Test
    public void networkErrors_areDisconnect() {
        assertTrue(FlvReconnectPolicy.isLiveDisconnect(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, null));
        assertTrue(FlvReconnectPolicy.isLiveDisconnect(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, null));
    }

    @Test
    public void eofInCauseChain_isDisconnect() {
        // media3 1.4.1 没有 IO_EOF，上游断开常被包成 UnexpectedLoaderException -> EOFException
        Throwable cause = new RuntimeException(new java.io.EOFException("stream ended"));
        assertTrue(FlvReconnectPolicy.isLiveDisconnect(
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED, cause));
    }

    @Test
    public void positionOutOfRange_isNotDisconnect() {
        // 定位错误重连治不了，重试只会把同一个错再报一遍
        assertFalse(FlvReconnectPolicy.isLiveDisconnect(
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, null));
    }

    @Test
    public void badHttpStatus_isNotDisconnect() {
        // 403 版权/鉴权：重连只会再挨一次拒绝，且会把源健康度拖坏
        assertFalse(FlvReconnectPolicy.isLiveDisconnect(
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, null));
    }

    @Test
    public void parsingError_isNotDisconnect() {
        assertFalse(FlvReconnectPolicy.isLiveDisconnect(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, null));
    }

    // ===== 解析失败判定（用于 HLS→Progressive 降级） =====

    @Test
    public void containerUnsupported_isParseFailure() {
        assertTrue(FlvReconnectPolicy.isParseFailure(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, null));
        assertTrue(FlvReconnectPolicy.isParseFailure(
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED, null));
    }

    @Test
    public void parserExceptionInCause_isParseFailure() {
        // 「无后缀其实是 FLV」的典型形态：HLS 工厂解析出一堆非 m3u8 内容
        Throwable cause = new RuntimeException(new ParserException("not m3u8"));
        assertTrue(FlvReconnectPolicy.isParseFailure(
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED, cause));
    }

    @Test
    public void plainIoError_isNotParseFailure() {
        assertFalse(FlvReconnectPolicy.isParseFailure(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, null));
    }

    // ===== 退避表 =====

    @Test
    public void backoff_1s_2s_4s() {
        assertEquals(1_000L, FlvReconnectPolicy.backoffMs(1));
        assertEquals(2_000L, FlvReconnectPolicy.backoffMs(2));
        assertEquals(4_000L, FlvReconnectPolicy.backoffMs(3));
        // 越界按最后一次，不再倍增
        assertEquals(4_000L, FlvReconnectPolicy.backoffMs(4));
        assertEquals(4_000L, FlvReconnectPolicy.backoffMs(99));
    }

    // ===== 限次闸门 =====

    @Test
    public void gate_allowsThreeThenRejects() {
        FlvReconnectPolicy.Gate g = new FlvReconnectPolicy.Gate();
        assertEquals(1_000L, g.tryAcquire(0L));
        assertEquals(2_000L, g.tryAcquire(10_000L));
        assertEquals(4_000L, g.tryAcquire(20_000L));
        assertEquals(-1L, g.tryAcquire(30_000L));   // 第 4 次：窗口内拒绝
        assertEquals(-1L, g.tryAcquire(30_100L));   // 仍拒，且不累加
    }

    @Test
    public void gate_reopensAfterWindow() {
        FlvReconnectPolicy.Gate g = new FlvReconnectPolicy.Gate();
        g.tryAcquire(0L);
        g.tryAcquire(1_000L);
        g.tryAcquire(2_000L);
        assertEquals(-1L, g.tryAcquire(3_000L));
        // 超窗（60s）后重新拥有完整额度，退避从头开始
        assertEquals(1_000L, g.tryAcquire(FlvReconnectPolicy.WINDOW_MS));
    }

    @Test
    public void gate_resetRestoresQuota() {
        FlvReconnectPolicy.Gate g = new FlvReconnectPolicy.Gate();
        g.tryAcquire(0L);
        g.tryAcquire(1_000L);
        g.tryAcquire(2_000L);
        assertEquals(-1L, g.tryAcquire(3_000L));
        g.reset(); // 播放恢复正常后调用
        assertEquals(1_000L, g.tryAcquire(4_000L));
    }
}
