package org.abs.app.playback

import org.abs.model.Chapter

enum class PlayMethod(val label: String) { DIRECT("Direct"), DIRECT_STREAM("Direct stream"), TRANSCODE("Transcode"), LOCAL("Local") }

data class NowPlaying(
    val itemId: String, val episodeId: String?, val title: String, val author: String, val coverModel: String?,
    val method: PlayMethod, val chapters: List<Chapter>, val durationMs: Long,
    val positionMs: Long = 0, val playing: Boolean = false, val buffering: Boolean = false, val speed: Float = 1f,
    val syncFailed: Boolean = false, val sleepRemainingSec: Int = 0, val sleepIsChapter: Boolean = false,
    val error: String? = null,
)
