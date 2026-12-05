package org.abs.model

import org.junit.Assert.*
import org.junit.Test

class LocalTest {
    private val tracks = listOf(AudioTrack(1, "11", 60.0, metadata = FileMetadata("a/..b.mp3", size = 5)), AudioTrack(2, "12", 60.0, title = "two"))
    private val item = LibraryItem("i", media = Media(tracks = tracks, coverPath = "/c", ebookFile = EbookFile("9", "EPUB")))

    @Test fun plansAudioEbookAndCover() {
        val plan = planDownload(item, null)
        assertEquals(listOf("001-a_..b.mp3", "002-two", "ebook.epub", "cover.img"), plan.map { it.name })
        assertEquals("/api/items/i/file/11/download", plan.first().url)
        assertTrue(plan.none { it.name.contains('/') })
    }
    @Test fun episodePlanHasOnlyThatEpisode() {
        val podcast = LibraryItem("p", media = Media(episodes = listOf(Episode("e", audioTrack = AudioTrack(ino = "5", title = "ep")), Episode("f"))))
        assertEquals(listOf("001-ep"), planDownload(podcast, "e").map { it.name })
        assertTrue(planDownload(podcast, "f").isEmpty())
    }
    @Test fun reorderRenumbersTracks() {
        val local = LocalItem("i", title = "t", tracks = (1..3).map { LocalTrack(it, "t$it", "p$it", 1.0) })
        val moved = local.reordered(2, 0)
        assertEquals(listOf("t3", "t1", "t2"), moved.tracks.map { it.title }); assertEquals(listOf(1, 2, 3), moved.tracks.map { it.index })
        assertSame(local, local.reordered(0, 9))
    }
}
