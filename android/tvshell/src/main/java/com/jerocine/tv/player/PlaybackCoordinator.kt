package com.jerocine.shell.playback

import com.jerocine.shell.data.PlayInfoResp

fun interface PlayInfoLoader {
    suspend fun load(mid: Long, source: String?, episode: Int): PlayInfoResp
}

class PlaybackCoordinator(
    private val playInfoLoader: PlayInfoLoader,
) {
    suspend fun prepare(
        mid: Long,
        source: String,
        episode: Int,
        resumeSec: Double,
        skipIntroSec: Int,
        skipOutroSec: Int,
    ): NativePlayerPayload {
        val info = playInfoLoader.load(mid, source.ifBlank { null }, episode)
        return buildNativePlayerPayload(
            info = info,
            requestedSource = source.ifBlank { info.currentSource },
            requestedEpisode = episode,
            skipIntroSec = skipIntroSec,
            skipOutroSec = skipOutroSec,
            resumeSec = resumeSec,
        ) ?: error("播放地址为空")
    }
}
