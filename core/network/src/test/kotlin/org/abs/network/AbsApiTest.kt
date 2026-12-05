package org.abs.network

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.abs.model.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

private fun fixture(name: String) = AbsApiTest::class.java.getResource("/fixtures/$name.json")!!.readText()

/** Decoding is checked against responses captured from a real 2.38.0 server. */
class FixtureTest {
    @Test fun status() = assertTrue(isServerSupported(AbsJson.decodeFromString<ServerStatus>(fixture("status")).serverVersion))
    @Test fun login() = assertEquals("root", AbsJson.decodeFromString<LoginResponse>(fixture("login")).user.username)
    @Test fun libraries() = assertEquals("Books", AbsJson.decodeFromString<LibrariesResponse>(fixture("libraries")).libraries.single().name)
    @Test fun items() {
        val page = AbsJson.decodeFromString<ItemsPage>(fixture("items"))
        assertEquals(2, page.total)
        assertTrue(page.results.all { it.title.isNotEmpty() && it.author.isNotEmpty() && it.hasAudio })
    }
    @Test fun item() {
        val item = AbsJson.decodeFromString<LibraryItem>(fixture("item"))
        assertTrue(item.media.tracks.isNotEmpty() && item.libraryFiles.isNotEmpty())
    }
    @Test fun playbackSession() {
        val s = AbsJson.decodeFromString<PlaybackSession>(fixture("play"))
        assertEquals(120.0, s.duration, 0.5)
        assertEquals(listOf("One", "Two"), s.chapters.map { it.title })
        assertTrue(s.audioTracks.single().contentUrl.startsWith("/api/items/"))
    }
    @Test fun shelves() = assertTrue(AbsJson.decodeFromString(ListSerializer(Shelf.serializer()), fixture("personalized")).any { it.id == "recently-added" })
    @Test fun browseResponses() {
        assertEquals("Test Saga", AbsJson.decodeFromString<SeriesPage>(fixture("series")).results.single().name)
        assertEquals(2, AbsJson.decodeFromString<AuthorsResponse>(fixture("authors")).authors.size)
        assertEquals(2, AbsJson.decodeFromString<FilterData>(fixture("filterdata")).authors.size)
        AbsJson.decodeFromString<SearchResults>(fixture("search"))
        AbsJson.decodeFromString<User>(fixture("me"))
        AbsJson.decodeFromString<ListeningStats>(fixture("stats"))
    }
}

class AbsApiTest {
    private val server = MockWebServer()
    private var tokens = Tokens("old", "r1")
    private var expired = false
    private val store = object : TokenStore {
        override fun tokens() = tokens
        override fun update(tokens: Tokens) { this@AbsApiTest.tokens = tokens }
        override fun expired() { expired = true }
    }

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private fun url() = server.url("/abs").toString()
    private fun api() = AbsApi(url(), absHttpClient(url(), store, mapOf("CF-Id" to "x"), OkHttpClient()))
    private fun reply(code: Int, body: String = "{}") = server.enqueue(MockResponse.Builder().code(code).body(body).build())

    @Test fun sendsAuthAndCustomHeadersUnderSubfolder() = runTest {
        reply(200, """{"libraries":[]}""")
        api().libraries()
        val r = server.takeRequest()
        assertEquals("/abs/api/libraries", r.url.encodedPath)
        assertEquals("Bearer old", r.headers["Authorization"])
        assertEquals("x", r.headers["CF-Id"])
    }

    @Test fun refreshesOnceOn401AndRetries() = runTest {
        reply(401); reply(200, """{"user":{"id":"u","accessToken":"new","refreshToken":"r2"}}"""); reply(200, """{"libraries":[]}""")
        api().libraries()
        server.takeRequest()
        assertEquals("r1", server.takeRequest().headers["x-refresh-token"])
        assertEquals("Bearer new", server.takeRequest().headers["Authorization"])
        assertEquals(Tokens("new", "r2"), tokens)
        assertFalse(expired)
    }

    @Test fun rejectedRefreshExpiresSession() = runTest {
        reply(401); reply(401)
        val e = runCatching { api().libraries() }.exceptionOrNull() as ApiException
        assertEquals(401, e.status)
        assertTrue(expired)
    }

    @Test fun serverErrorDuringRefreshKeepsSession() = runTest {
        reply(401); reply(502)
        assertTrue(runCatching { api().libraries() }.isFailure)
        assertFalse(expired)
    }

    @Test fun credentialsNeverGoToOtherHosts() {
        val other = MockWebServer().apply { start() }
        other.enqueue(MockResponse.Builder().code(200).build())
        absHttpClient(url(), store, mapOf("CF-Id" to "x")).newCall(okhttp3.Request.Builder().url(other.url("/feed")).build()).execute().close()
        val r = other.takeRequest()
        assertNull(r.headers["Authorization"]); assertNull(r.headers["CF-Id"])
        other.close()
    }

    @Test fun itemsQueryIsEncoded() = runTest {
        reply(200)
        api().items("lib", 2, 50, "media.metadata.title", true, encodeFilter("genres", "Sci Fi"), true)
        val u = server.takeRequest().url
        assertEquals("2", u.queryParameter("page")); assertEquals("1", u.queryParameter("desc")); assertEquals("1", u.queryParameter("collapseseries"))
        assertEquals("genres.U2NpJTIwRmk=", u.queryParameter("filter"))
    }

    @Test fun loginAsksForTokens() = runTest {
        reply(200, """{"user":{"id":"u"}}""")
        api().login("a", "b")
        val r = server.takeRequest()
        assertEquals("true", r.headers["x-return-tokens"]); assertNull(r.headers["Authorization"])
    }

    @Test fun addressNormalisation() {
        assertEquals("http://nas:13378", normalizeServerAddress(" nas:13378/ "))
        assertEquals("https://h/abs", normalizeServerAddress("https://h/abs/"))
        assertNull(normalizeServerAddress("ftp://h")); assertNull(normalizeServerAddress("  "))
    }

    @Test fun versionGate() {
        assertTrue(isServerSupported("2.26.0")); assertTrue(isServerSupported("3.0.0"))
        assertFalse(isServerSupported("2.25.9")); assertFalse(isServerSupported(""))
    }

    @Test fun oidcPkce() {
        // RFC 7636 appendix B
        val r = OidcRequest("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk", "s")
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", r.challenge)
        assertEquals(43, r.challenge.length)
        assertTrue(r.authorizeUrl("http://h/").startsWith("http://h/auth/openid?"))
        assertNull(r.callbackUrl("http://h", "c", "wrong"))
        assertTrue(r.callbackUrl("http://h", "c", "s")!!.contains("code_verifier="))
    }

    @Test fun logsAreMasked() {
        val masked = maskSecrets("GET https://my.host/api?token=abc Bearer xyz eyJa.bb.cc password: hunter2")
        listOf("my.host", "abc", "xyz", "eyJa", "hunter2").forEach { assertFalse(it, masked.contains(it)) }
    }
}

class AbsAdminApiTest {
    private val server = MockWebServer()
    private lateinit var api: AbsApi

    @Before fun start() { server.start(); api = AbsApi(server.url("/").toString(), OkHttpClient()) }
    @After fun stop() = server.close()

    private fun reply(body: String, code: Int = 200) = server.enqueue(MockResponse.Builder().code(code).body(body).build())

    @Test fun untypedCallSendsJsonAndToleratesPlainOk() = runTest {
        reply("OK"); reply("""{"a":1}""")
        assertEquals(kotlinx.serialization.json.JsonNull, api.call("PATCH", "/api/settings", kotlinx.serialization.json.JsonPrimitive(1)))
        assertEquals("1", api.call("GET", "/api/x").text("a"))
        val sent = server.takeRequest()
        assertEquals("PATCH", sent.method)
        assertEquals("1", sent.body!!.utf8())
    }

    @Test fun uploadStreamsFieldsAndFiles() = runTest {
        reply("OK")
        api.upload("/api/upload", mapOf("title" to "T"), listOf(UploadPart("0", "a.mp3", 3) { "abc".byteInputStream() }))
        val body = server.takeRequest().body!!.utf8()
        assertTrue("name=\"title\"" in body && "filename=\"a.mp3\"" in body && "abc" in body)
    }

    @Test fun downloadWritesTheBodyAndReportsErrors() = runTest {
        reply("data"); reply("no", 403)
        val out = java.io.ByteArrayOutputStream()
        api.download("/file", out)
        assertEquals("data", out.toString())
        val failure = runCatching { api.download("/file", out) }.exceptionOrNull()
        assertEquals(403, (failure as ApiException).status)
    }
}
