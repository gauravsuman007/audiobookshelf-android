package org.abs.app

import org.abs.model.slugify
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.abs.app.data.Cipherer
import org.abs.app.data.ConnectionStore
import org.abs.app.data.SettingsStore
import org.abs.app.downloads.fetchResumable
import org.abs.app.playback.BrowseTree
import org.abs.app.ui.*
import org.abs.model.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class AppLogicTest {
    @get:Rule val tmp = TemporaryFolder()
    private val context: android.content.Context get() = ApplicationProvider.getApplicationContext()

    private object Reverse : Cipherer {
        override fun encrypt(plain: String) = plain.reversed()
        override fun decrypt(stored: String) = stored.reversed()
    }
    private fun connection(id: String) = ServerConnection(id, id, "http://h", "u", "n", "secret-token")

    @Test fun connectionsPersistThroughTheCipher() {
        val store = ConnectionStore(context, Reverse)
        store.upsert(connection("a")); store.upsert(connection("b")); store.upsert(connection("a"))
        val reopened = ConnectionStore(context, Reverse)
        assertEquals(listOf("b", "a"), reopened.value.list.map { it.id }); assertEquals("a", reopened.value.activeId)
        assertFalse(context.getSharedPreferences("servers", 0).getString("data", "")!!.contains("secret-token"))
        reopened.remove("a")
        assertNull(reopened.value.active)
    }

    @Test fun settingsPersistAndKeepDeviceId() {
        val first = SettingsStore(context)
        first.update { it.copy(jumpForwardSec = 30) }
        val second = SettingsStore(context)
        assertEquals(30, second.value.jumpForwardSec); assertEquals(first.value.deviceId, second.value.deviceId)
    }

    @Test fun downloadResumesWithRange() = runBlocking {
        val server = MockWebServer().apply { start() }
        val target = File(tmp.root, "a.mp3")
        File(target.path + ".part").writeText("abc")
        server.enqueue(MockResponse.Builder().code(206).body("def").build())
        fetchResumable(OkHttpClient(), server.url("/f").toString(), target) {}
        assertEquals("bytes=3-", server.takeRequest().headers["Range"]); assertEquals("abcdef", target.readText())
        server.close()
    }

    @Test fun downloadRestartsWhenRangeIsIgnoredAndReportsErrors() = runBlocking {
        val server = MockWebServer().apply { start() }
        val target = File(tmp.root, "b.mp3")
        File(target.path + ".part").writeText("old")
        server.enqueue(MockResponse.Builder().code(200).body("whole").build())
        server.enqueue(MockResponse.Builder().code(404).build())
        fetchResumable(OkHttpClient(), server.url("/f").toString(), target) {}
        assertEquals("whole", target.readText())
        assertTrue(runCatching { fetchResumable(OkHttpClient(), server.url("/f").toString(), File(tmp.root, "c")) {} }.isFailure)
        assertFalse(File(tmp.root, "c").exists())
        server.close()
    }

    @Test fun customHeadersParsing() {
        assertEquals(mapOf("CF-Id" to "a:b"), parseHeaders("CF-Id: a:b\nbad line\n: x\nSp ace: y\nU: ü"))
    }

    @Test fun episodeFilterAndSort() {
        val episodes = listOf(Episode("1", title = "b", publishedAt = 1), Episode("2", title = "a", publishedAt = 2))
        val progress = mapOf("1" to MediaProgress(progress = 0.5))
        assertEquals(listOf("2", "1"), filterEpisodes(episodes, { null }, EpisodeFilter.ALL, EpisodeSort.NEWEST).map { it.id })
        assertEquals(listOf("1"), filterEpisodes(episodes, { progress[it.id] }, EpisodeFilter.IN_PROGRESS, EpisodeSort.NEWEST).map { it.id })
        assertEquals(listOf("2"), filterEpisodes(episodes, { progress[it.id] }, EpisodeFilter.UNPLAYED, EpisodeSort.TITLE).map { it.id })
    }

    @Test fun filtersAndSortsMatchMediaType() {
        val data = FilterData(genres = listOf("Sci Fi"))
        assertEquals("genres.U2NpJTIwRmk=", filterGroups(data, "book")["Genre"]!!.single().second)
        assertNull(filterGroups(data, "podcast")["Progress"])
        assertFalse(sortOptions("podcast").any { it.value == "media.duration" })
        assertEquals("D", jumpLabel(LibraryItem("i", media = Media(Metadata(title = "dune"))), "media.metadata.title"))
        assertNull(jumpLabel(LibraryItem("i"), "size"))
    }

    @Test fun autoMediaIdsAreValidated() {
        assertEquals("i" to null, BrowseTree.parsePlayable("play|i|"))
        assertEquals("i" to "e", BrowseTree.parsePlayable("play|i|e"))
        assertNull(BrowseTree.parsePlayable("books|x|A")); assertNull(BrowseTree.parsePlayable("play||")); assertNull(BrowseTree.parsePlayable(null))
    }

    @Test fun translationsLoadFromAssets() {
        assertNotEquals("fallback", loadTranslations(context, "de").get("ButtonCancel", "fallback"))
    }

    @Test fun formattingHelpers() {
        assertEquals("1.5 MB", formatSize(1_572_864)); assertEquals("my-book-2", slugify("My Book, #2!")); assertEquals("http://••••••/x", maskAddress("http://h:1/x"))
    }
}
