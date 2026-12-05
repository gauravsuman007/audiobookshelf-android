package org.abs.app

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.abs.app.data.AbsDatabase
import org.abs.app.data.Repository
import org.abs.model.LocalSession
import org.abs.model.MediaProgress
import org.abs.network.AbsApi
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RepositoryTest {
    private val server = MockWebServer()
    private lateinit var db: AbsDatabase
    private lateinit var repo: Repository
    private var now = 1000L

    @Before fun setUp() {
        server.start()
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AbsDatabase::class.java).allowMainThreadQueries().build()
        repo = Repository("s1", AbsApi(server.url("/").toString(), OkHttpClient()), db.dao()) { now }
    }
    @After fun tearDown() { db.close(); server.close() }

    private fun reply(code: Int, body: String = "{}") = server.enqueue(MockResponse.Builder().code(code).body(body).build())
    private fun session(id: String) = LocalSession(id, "book", duration = 100.0, startTime = 0.0, currentTime = 5.0, timeListening = 5.0, startedAt = 1, updatedAt = 2)
    private val libraries = """{"libraries":[{"id":"l","name":"Books"}]}"""

    @Test fun servesCacheWhenServerFails() = runBlocking {
        reply(200, libraries); reply(503)
        assertFalse(repo.libraries().stale)
        val again = repo.libraries()
        assertTrue(again.stale); assertEquals("Books", again.value.single().name)
    }

    @Test fun clientErrorsAreNotHiddenByCache() = runBlocking {
        reply(200, libraries); reply(403)
        repo.libraries()
        assertTrue(runCatching { repo.libraries() }.isFailure)
    }

    @Test fun cacheIsScopedPerConnection() = runBlocking {
        reply(200, libraries); reply(503)
        repo.libraries()
        val other = Repository("s2", repo.api, db.dao())
        assertTrue(runCatching { other.libraries() }.isFailure)
    }

    @Test fun newestProgressWins() = runBlocking {
        repo.saveLocalProgress("b", null, 50.0, 100.0)
        assertFalse(repo.merge(MediaProgress(libraryItemId = "b", currentTime = 10.0, lastUpdate = 500)))
        assertEquals(50.0, repo.progress("b", null)!!.currentTime, 0.0)
        assertTrue(repo.merge(MediaProgress(libraryItemId = "b", currentTime = 70.0, lastUpdate = 2000)))
        assertEquals(70.0, repo.progress("b", null)!!.currentTime, 0.0)
        assertTrue(db.dao().dirtyProgress("s1").isEmpty())
    }

    @Test fun nearTheEndCountsAsFinished() = runBlocking {
        repo.saveLocalProgress("b", null, 95.0, 100.0)
        assertTrue(repo.progress("b", null)!!.isFinished)
        assertEquals(1.0, repo.progress("b", null)!!.progress, 0.0)
    }

    @Test fun failedFlushKeepsEverythingQueued() = runBlocking {
        repo.queueSession(session("a")); repo.saveLocalProgress("b", null, 5.0, 100.0)
        reply(500)
        assertFalse(repo.flush())
        assertEquals(1, db.dao().pending("s1").size); assertEquals(1, db.dao().dirtyProgress("s1").size)
        reply(200); reply(200)
        assertTrue(repo.flush())
        assertTrue(db.dao().pending("s1").isEmpty() && db.dao().dirtyProgress("s1").isEmpty())
    }

    @Test fun rejectedRecordDoesNotBlockTheQueue() = runBlocking {
        repo.queueSession(session("gone")); repo.queueSession(session("ok"))
        reply(404); reply(200)
        assertTrue(repo.flush())
        assertTrue(db.dao().pending("s1").isEmpty())
    }

    @Test fun localOnlyBooksAreNeverSent() = runBlocking {
        repo.saveLocalProgress("local-abc", null, 5.0, 100.0)
        assertTrue(repo.flush())
        assertEquals(0, server.requestCount)
    }

    @Test fun seriesAreRequestedWithARealLimit() = runBlocking {
        reply(200, """{"results":[],"total":0}""")
        repo.series("l")
        assertEquals("10000", server.takeRequest().url.queryParameter("limit"))
    }

    @Test fun historyIsPerItem() = runBlocking {
        repo.addHistory("b", null, "play", 1.0); now = 2000; repo.addHistory("b", null, "pause", 2.0); repo.addHistory("c", null, "play", 0.0)
        assertEquals(listOf("pause", "play"), repo.history("b", null).map { it.event })
    }

    @Test fun searchFallsBackToCachedItems() = runBlocking {
        reply(200, """{"id":"i","mediaType":"book","media":{"metadata":{"title":"Dune"}}}""")
        repo.item("i")
        server.close()
        assertEquals("Dune", repo.search("l", "dun").book.single().libraryItem.title)
    }
}
