package com.jerocine.player;

/**
 * 切台装载路径决策（纯函数，无 Android 依赖，JVM 可测）。
 *
 * <p>M2 的核心优化判据：**同源、表未变、换频道**时只需在既有 playlist 上 seek，
 * 无需 {@code setMediaItems + prepare} 重建整条 timeline。
 *
 * <ul>
 *   <li>{@link Mode#SEEK_ONLY}：复用已装载的 playlist，只 seekToDefaultPosition，
 *       省掉一次 timeline 重建（以及随之而来的一次装载抖动）。</li>
 *   <li>{@link Mode#RELOAD_PLAYLIST}：必须整表重设 —— 换源、频道数变化、首次装载、
 *       以及**同频道**（保持改造前的重载语义，不悄悄改变既有行为）。</li>
 * </ul>
 *
 * <p>为什么同频道仍走重载：改造前 {@code loadChannel} 对同频道就是重载；请求方
 * （{@link LiveKeyPolicy#stepChannel}、点击切台）已在上游挡掉「原地切台」，此路只作兜底，
 * 保持原语义比「顺手优化成跳过」更安全 —— 跳过会让「点当前频道无任何反馈」。
 */
public final class LivePlaylistSwitcher {

    /** 装载路径。 */
    public enum Mode { SEEK_ONLY, RELOAD_PLAYLIST }

    private LivePlaylistSwitcher() {}

    /**
     * @param loadedSourceIndex 播放器里当前 playlist 所属的源下标（从未装载为 -1）
     * @param targetSourceIndex 目标源下标
     * @param playlistSize      播放器里当前 playlist 的条目数
     * @param channelCount      目标源的频道数
     * @param currentIndex      播放器当前播放项下标
     * @param targetIndex       目标频道下标
     */
    public static Mode decide(int loadedSourceIndex, int targetSourceIndex,
                              int playlistSize, int channelCount,
                              int currentIndex, int targetIndex) {
        if (channelCount <= 0 || playlistSize <= 0) return Mode.RELOAD_PLAYLIST;
        if (loadedSourceIndex != targetSourceIndex) return Mode.RELOAD_PLAYLIST;
        if (playlistSize != channelCount) return Mode.RELOAD_PLAYLIST;
        if (targetIndex == currentIndex) return Mode.RELOAD_PLAYLIST;
        return Mode.SEEK_ONLY;
    }
}
