package com.jerocine.shell.data

fun isPlayerHistoryEvent(name: String): Boolean =
    name == "playerProgress" || name == "playerClosed" || name == "playerEpisodeChange"
