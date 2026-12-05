package org.abs.model

import org.junit.Assert.*
import org.junit.Test

class LibraryTest {
    private val series = listOf("c" to "3", "a" to "1", "j" to "10", "b" to "2")
    @Test fun nextBooksFollowSequenceAndSkipFinished() {
        assertEquals(listOf("c", "j"), nextInSeries(series, "a", 2) { it == "b" })
        assertEquals(emptyList<String>(), nextInSeries(series, "j", 2) { false })
        assertEquals(emptyList<String>(), nextInSeries(series, "zz", 2) { false })
        assertEquals(emptyList<String>(), nextInSeries(series, "a", 0) { false })
    }
    @Test fun scansFolderInNaturalOrder() {
        val s = scanFolder("x", listOf("10.mp3", "2.MP3", "art.png", "Cover.jpg", "notes.txt", "b.epub"))!!
        assertEquals(listOf("2.MP3", "10.mp3"), s.audio); assertEquals("Cover.jpg", s.cover); assertEquals("b.epub", s.ebook)
        assertNull(scanFolder("x", listOf("a.txt", "cover.jpg")))
    }
    @Test fun matchesOnlyUnambiguousTitles() {
        val items = listOf("1" to "Multi File Book", "2" to "Dune", "3" to "dune!")
        assertEquals("1", matchByTitle("1 - multi file book", items))
        assertNull(matchByTitle("Dune", items)); assertNull(matchByTitle("Multi", items)); assertNull(matchByTitle("--", items))
    }
}
