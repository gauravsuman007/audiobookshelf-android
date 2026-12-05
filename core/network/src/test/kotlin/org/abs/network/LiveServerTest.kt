package org.abs.network

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.abs.model.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Runs the app's API client against a real server. Skipped unless ABS_URL is set.
 * The server needs a folder at /audiobooks holding at least one audio book (CI generates one).
 * A fresh server is initialised with root/root; otherwise set ABS_USER and ABS_PASSWORD.
 */
class LiveServerTest {
    private val url = System.getenv("ABS_URL")?.trimEnd('/')
    private val user = System.getenv("ABS_USER") ?: "root"
    private val password = System.getenv("ABS_PASSWORD") ?: "root"
    private val plain = OkHttpClient()

    private fun raw(method: String, path: String, body: String? = null, token: String? = null, range: String? = null): Pair<Int, ByteArray> {
        val b = Request.Builder().url(url + path)
            .method(method, body?.toRequestBody("application/json".toMediaType()))
        token?.let { b.header("Authorization", "Bearer $it") }
        range?.let { b.header("Range", it) }
        return plain.newCall(b.build()).execute().use { it.code to (it.body?.bytes() ?: ByteArray(0)) }
    }

    @Test fun appFlowsWorkAgainstTheServer() = runBlocking {
        assumeTrue("ABS_URL not set", url != null)
        val base = url!!

        val status = AbsApi(base, plain).status()
        assertTrue("server ${status.serverVersion} is not supported", isServerSupported(status.serverVersion))
        if (!status.isInit) {
            val init = buildJsonObject { putJsonObject("newRoot") { put("username", user); put("password", password) } }
            assertEquals(200, raw("POST", "/init", init.toString()).first)
        }

        val login = AbsApi(base, plain).login(user, password)
        assertNotNull("login must return an access token", login.user.accessToken)
        assertNotNull("login must return a refresh token", login.user.refreshToken)
        var tokens = Tokens(login.user.accessToken, login.user.refreshToken)
        val store = object : TokenStore {
            override fun tokens() = tokens
            override fun update(t: Tokens) { tokens = t }
            override fun expired() = fail("refresh was rejected")
        }
        val api = AbsApi(base, absHttpClient(base, store, emptyMap(), plain))

        val refreshed = api.refresh(tokens.refresh!!)
        assertNotNull(refreshed.user.accessToken)
        tokens = Tokens(refreshed.user.accessToken, refreshed.user.refreshToken ?: tokens.refresh)

        val me = api.me()
        assertEquals(user, me.username)

        var library = api.libraries().firstOrNull { it.mediaType == "book" }
        if (library == null) {
            val body = buildJsonObject {
                put("name", "Books"); put("mediaType", "book")
                putJsonArray("folders") { addJsonObject { put("fullPath", "/audiobooks") } }
            }
            api.call("POST", "/api/libraries", body)
            library = api.libraries().first { it.mediaType == "book" }
            api.postRaw("/api/libraries/${library.id}/scan")
        }

        var page = api.items(library.id, 0, 20, "media.metadata.title", false, null, false)
        repeat(60) { if (page.results.none { it.hasAudio }) { delay(1000); page = api.items(library.id, 0, 20, "media.metadata.title", false, null, false) } }
        assertTrue("the scan found no audio books", page.results.any { it.hasAudio })

        val item = api.item(page.results.first { it.hasAudio }.id)
        assertTrue(item.media.tracks.isNotEmpty())
        api.personalized(library.id)
        api.filterData(library.id)
        api.search(library.id, item.title.take(3))
        api.series(library.id)
        api.authors(library.id)
        api.listeningStats()

        val session = api.play(item.id, null, PlayRequest(DeviceInfo("contract-test"), listOf("audio/mpeg", "audio/mp4", "audio/flac")))
        assertTrue(session.audioTracks.isNotEmpty())
        val track = session.audioTracks.first()

        // What a Cast receiver loads: no headers, no token.
        val castPath = castUrl(api.absolute(track.contentUrl), base, CastTrack(session.id, track.index, session.playMethod == 2)).removePrefix(base)
        if (session.playMethod != 2) {
            assertTrue(castPath, castPath.startsWith("/public/session/"))
            val (code, bytes) = raw("GET", castPath, range = "bytes=0-1023")
            assertTrue("track fetch without token returned $code", code == 200 || code == 206)
            assertTrue(bytes.isNotEmpty())
        }

        api.syncSession(session.id, SyncPayload(5.0, 5.0, session.duration))
        api.closeSession(session.id, SyncPayload(6.0, 1.0, session.duration))
        if (session.playMethod != 2) assertEquals(404, raw("GET", castPath).first)

        val progress = api.item(item.id)
        assertNotNull(progress)
    }
}
