package org.abs.model

import kotlinx.serialization.Serializable

@Serializable
data class Chapter(val id: Int = 0, val start: Double, val end: Double, val title: String = "")

data class TrackPosition(val trackIndex: Int, val offsetMs: Long)

/** Maps whole-book time to (track, offset) for books split across several files. */
class BookTimeline(trackDurationsSec: List<Double>, val chapters: List<Chapter> = emptyList()) {
    private val durations = trackDurationsSec.map { (it.coerceAtLeast(0.0) * 1000).toLong() }
    private val starts = durations.runningFold(0L, Long::plus)
    val trackCount: Int = durations.size
    val durationMs: Long = starts.last()

    fun trackStartMs(index: Int): Long = starts[index]

    fun toTrackPosition(bookMs: Long): TrackPosition {
        if (durations.isEmpty()) return TrackPosition(0, 0)
        val t = bookMs.coerceIn(0, durationMs)
        // Last track that starts at or before t; the very end belongs to the final track.
        var i = durations.lastIndex
        while (i > 0 && starts[i] > t) i--
        return TrackPosition(i, t - starts[i])
    }

    fun toBookMs(trackIndex: Int, offsetMs: Long): Long {
        if (durations.isEmpty()) return 0
        val i = trackIndex.coerceIn(0, durations.lastIndex)
        return (starts[i] + offsetMs).coerceIn(0, durationMs)
    }

    fun chapterIndexAt(bookMs: Long): Int? =
        chapters.indexOfLast { bookMs >= (it.start * 1000).toLong() }.takeIf { it >= 0 }

    fun nextChapterStartMs(bookMs: Long): Long? =
        chapters.map { (it.start * 1000).toLong() }.firstOrNull { it > bookMs }

    /** Restarts the current chapter, or goes to the one before when within [graceMs] of its start. */
    fun previousChapterStartMs(bookMs: Long, graceMs: Long = 3000): Long {
        val i = chapterIndexAt(bookMs) ?: return 0
        val start = (chapters[i].start * 1000).toLong()
        return if (bookMs - start > graceMs || i == 0) start else (chapters[i - 1].start * 1000).toLong()
    }
}
