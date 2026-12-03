package com.jerocine.player;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** LivePlaylistSwitcher 切台装载路径判定单测（M2 快路径）。 */
public class LivePlaylistSwitcherTest {

    /** 已装载源 A 的 10 频道整表，正在播 3。 */
    private static LivePlaylistSwitcher.Mode decide(int loadedSource, int targetSource,
                                                    int playlistSize, int channelCount,
                                                    int currentIndex, int targetIndex) {
        return LivePlaylistSwitcher.decide(loadedSource, targetSource,
                playlistSize, channelCount, currentIndex, targetIndex);
    }

    @Test
    public void sameSourceSameSize_otherChannel_seekOnly() {
        // 典型切台：同源整表已在播放器里，只需 seek 到目标项，不必重建 timeline。
        assertEquals(LivePlaylistSwitcher.Mode.SEEK_ONLY,
                decide(0, 0, 10, 10, 3, 5));
    }

    @Test
    public void sourceChanged_reload() {
        // 换源：playlist 内容不同，必须整表重设。
        assertEquals(LivePlaylistSwitcher.Mode.RELOAD_PLAYLIST,
                decide(0, 1, 10, 10, 3, 5));
    }

    @Test
    public void playlistSizeMismatch_reload() {
        // 频道数变了（源被更新），旧表失效。
        assertEquals(LivePlaylistSwitcher.Mode.RELOAD_PLAYLIST,
                decide(0, 0, 10, 12, 3, 5));
    }

    @Test
    public void sameChannel_reload() {
        // 同频道：保持改造前的「重载」语义，避免悄悄改变既有行为。
        assertEquals(LivePlaylistSwitcher.Mode.RELOAD_PLAYLIST,
                decide(0, 0, 10, 10, 3, 3));
    }

    @Test
    public void neverLoaded_reload() {
        // 首次装载（loaded = -1）：无 playlist 可复用。
        assertEquals(LivePlaylistSwitcher.Mode.RELOAD_PLAYLIST,
                decide(-1, 0, 0, 10, -1, 0));
    }

    @Test
    public void emptySource_reload() {
        // 空频道表：没有可 seek 的目标。
        assertEquals(LivePlaylistSwitcher.Mode.RELOAD_PLAYLIST,
                decide(0, 0, 0, 0, -1, 0));
    }
}
