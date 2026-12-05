package org.abs.model

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class BookTimelineTest {
    private val book = BookTimeline(
        listOf(10.0, 20.0, 30.0),
        listOf(Chapter(0, 0.0, 15.0), Chapter(1, 15.0, 40.0), Chapter(2, 40.0, 60.0)),
    )

    @Test fun mapsAcrossTrackBoundaries() {
        assertEquals(TrackPosition(0, 9_999), book.toTrackPosition(9_999))
        assertEquals(TrackPosition(1, 0), book.toTrackPosition(10_000))
        assertEquals(TrackPosition(2, 30_000), book.toTrackPosition(99_000))
        assertEquals(TrackPosition(0, 0), book.toTrackPosition(-5))
    }

    @Test fun roundTripsOnRandomLayouts() {
        val r = Random(1)
        repeat(500) {
            val t = BookTimeline(List(r.nextInt(1, 20)) { r.nextDouble(0.0, 500.0) })
            val ms = r.nextLong(0, t.durationMs + 1)
            val p = t.toTrackPosition(ms)
            assertEquals(ms, t.toBookMs(p.trackIndex, p.offsetMs))
        }
    }

    @Test fun emptyBookIsSafe() {
        val t = BookTimeline(emptyList())
        assertEquals(TrackPosition(0, 0), t.toTrackPosition(100))
        assertEquals(0, t.toBookMs(3, 100))
        assertNull(t.chapterIndexAt(0))
    }

    @Test fun chapterNavigation() {
        assertEquals(1, book.chapterIndexAt(15_000))
        assertEquals(40_000L, book.nextChapterStartMs(15_000))
        assertNull(book.nextChapterStartMs(45_000))
        assertEquals(0L, book.previousChapterStartMs(16_000))
        assertEquals(15_000L, book.previousChapterStartMs(30_000))
    }

    @Test fun autoRewindSteps() {
        assertEquals(0, autoRewindMs(9_999))
        assertEquals(3_000, autoRewindMs(10_000))
        assertEquals(10_000, autoRewindMs(60_000))
        assertEquals(20_000, autoRewindMs(300_000))
        assertEquals(29_500, autoRewindMs(1_800_000))
    }

    @Test fun filterEncodingAndClock() {
        assertEquals("genres.U2NpJTIwRmk=", encodeFilter("genres", "Sci Fi"))
        assertEquals("1:01:05", formatClock(3_665_000))
        assertEquals("0:00", formatClock(-1))
    }
}
