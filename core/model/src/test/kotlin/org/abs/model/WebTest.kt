package org.abs.model

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class WebTest {
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    @Test fun adminsMayDoEverythingOthersFollowFlags() {
        assertTrue(Access("root").delete)
        assertTrue(Access("admin").upload)
        val user = Access("user", Permissions(update = true))
        assertTrue(user.update)
        assertFalse(user.delete)
        assertFalse(user.admin)
    }

    @Test fun jsonPathsReadAndWriteNestedValues() {
        val o = json("""{"metadata":{"title":"A","narrators":["x","y"],"year":null}}""")
        assertEquals("A", o.text("metadata.title"))
        assertEquals("", o.text("metadata.year"))
        assertEquals(listOf("x", "y"), o.strings("metadata.narrators"))
        val edited = o.with("metadata.title", JsonPrimitive("B")).with("new.flag", JsonPrimitive(true))
        assertEquals("B", edited.text("metadata.title"))
        assertTrue(edited.bool("new.flag"))
    }

    @Test fun changesContainsOnlyEditedFields() {
        val before = json("""{"a":1,"m":{"title":"A","author":"B"},"l":[1,2]}""")
        val after = before.with("m.title", JsonPrimitive("C"))
        assertEquals("""{"m":{"title":"C"}}""", changes(before, after).toString())
        assertTrue(changes(before, before).isEmpty())
    }

    @Test fun seriesTextRoundTrips() {
        val series = seriesFromText("Saga #2, Other")
        assertEquals("Saga", series[0].text("name"))
        assertEquals("2", series[0].text("sequence"))
        assertEquals("", series[1].text("sequence"))
        assertEquals("Saga #2, Other", seriesToText(series.objects()))
    }

    private val chapters = listOf(EditChapter("One", 0.0), EditChapter("Two", 100.0), EditChapter("Three", 200.0, locked = true))

    @Test fun shiftLeavesFirstAndLockedChapters() {
        assertEquals(listOf(0.0, 110.0, 200.0), Chapters.shift(chapters, 10.0, 300.0).map { it.start })
        assertEquals(listOf(0.0, 99.0, 200.0), Chapters.nudge(chapters, 1, -1.0, 300.0).map { it.start })
    }

    @Test fun insertGoesHalfwayToTheNext() {
        assertEquals(150.0, Chapters.insertAfter(chapters, 1, 300.0)[2].start, 0.0)
        assertEquals(250.0, Chapters.insertAfter(chapters, 2, 300.0)[3].start, 0.0)
    }

    @Test fun chapterValidationAndPayload() {
        assertTrue(Chapters.errors(chapters, 300.0).isEmpty())
        val bad = listOf(EditChapter("", 5.0), EditChapter("b", 5.0), EditChapter("c", 400.0))
        assertEquals(setOf(0, 1, 2), Chapters.errors(bad, 300.0).keys)
        val payload = Chapters.payload(chapters, 300.0).objects("chapters")
        assertEquals(100.0, payload[0].double("end"), 0.0)
        assertEquals(300.0, payload[2].double("end"), 0.0)
    }

    @Test fun bulkTitlesFollowTheNumberPattern() {
        assertEquals(listOf("Part 3", "Part 4"), Chapters.bulk("Part 3", 2))
        assertEquals(listOf("Track 09", "Track 10"), Chapters.bulk("Track 09", 2))
        assertEquals(listOf("Scene 1", "Scene 2"), Chapters.bulk("Scene", 2))
    }

    @Test fun tracksBrandingAndTitleMapping() {
        assertEquals(listOf(0.0, 60.0), Chapters.fromTracks(listOf("a.mp3" to 60.0, "b.mp3" to 30.0)).map { it.start })
        assertEquals(listOf(0.0, 98.0, 198.0), Chapters.removeBranding(chapters, 2.0, 4.0, 300.0).map { it.start })
        assertEquals(listOf("x", "Two", "Three"), Chapters.mapTitles(chapters, listOf("x")).map { it.title })
    }

    @Test fun timesParseAndFormat() {
        assertEquals(90.5, parseTime("1:30.5")!!, 0.001)
        assertEquals(3600.0, parseTime("1:00:00")!!, 0.001)
        assertNull(parseTime("abc"))
        assertNull(parseTime("1:-2"))
        assertEquals("1:01:01.5", formatTime(3661.5))
    }

    @Test fun cronValidation() {
        Cron.presets.forEach { assertTrue(it.second, Cron.isValid(it.second)) }
        assertTrue(Cron.isValid("*/15 1-5 * * 0,6"))
        listOf("", "* * * *", "60 * * * *", "* 24 * * *", "*/0 * * * *", "a * * * *").forEach { assertFalse(it, Cron.isValid(it)) }
    }

    @Test fun queueKeepsItemsUniqueAndReorders() {
        val a = QueueEntry("a", null, "A")
        val b = QueueEntry("b", null, "B")
        val queue = Queue.add(Queue.add(Queue.add(emptyList(), a), b), a)
        assertEquals(listOf(a, b), queue)
        assertEquals(listOf(b, a), Queue.playNext(queue, b))
        assertEquals(listOf(b, a), Queue.move(queue, 1, 0))
        assertEquals(queue, Queue.move(queue, 0, 5))
        assertEquals(listOf(b), Queue.remove(queue, a))
        assertEquals(listOf(2, 1, 3), listOf(1, 2, 3).moved(0, 1))
    }

    @Test fun uploadPathsAndSlugs() {
        assertEquals(UploadGuess("Title", "Author", "Series"), guessFromPath("Author/Series/Title"))
        assertEquals(UploadGuess("Title", "Author", null), guessFromPath("Author - Title"))
        assertEquals(UploadGuess("Title", null, null), guessFromPath("Title"))
        assertEquals("a-book-2", slugify("A Book: 2!"))
    }

    @Test fun suggestionsPreferPrefixesAndSkipChosen() {
        val all = listOf("The Lantern Chronicles", "Test Saga", "Harbor Tales", "test saga")
        assertEquals(listOf("Test Saga", "The Lantern Chronicles"), suggest(all, "t").take(2))
        assertEquals(listOf("Harbor Tales"), suggest(all, "tal"))
        assertEquals(listOf("The Lantern Chronicles"), suggest(all, "the", listOf("Test Saga")))
        assertEquals(emptyList<String>(), suggest(all, "Harbor Tales"))
    }

    @Test fun reloadKeepsUnsavedEdits() {
        fun json(text: String) = kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
        val old = json("""{"metadata":{"title":"A","publisher":"P"},"tags":[]}""")
        val typed = json("""{"metadata":{"title":"Mine","publisher":"P"},"tags":[]}""")
        val fresh = json("""{"metadata":{"title":"A","publisher":"Q"},"tags":["x"]}""")
        assertEquals(json("""{"metadata":{"title":"Mine","publisher":"Q"},"tags":["x"]}"""), overlay(fresh, changes(old, typed)))
    }
}
