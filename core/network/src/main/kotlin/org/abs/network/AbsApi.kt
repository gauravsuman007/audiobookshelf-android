package org.abs.network

import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okio.source
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import org.abs.model.*

class ApiException(val status: Int, message: String) : Exception(message)

val AbsJson = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false; encodeDefaults = true; isLenient = true }

/** One file of a multipart upload; [size] is -1 when unknown. */
class UploadPart(val field: String, val name: String, val size: Long, val open: () -> java.io.InputStream)

/** Typed client for the Audiobookshelf REST API. [http] supplies auth, custom headers and TLS. */
class AbsApi(baseUrl: String, private val http: OkHttpClient) {
    val base = baseUrl.trimEnd('/')
    @PublishedApi internal val client = HttpClient(OkHttp) { engine { preconfigured = http }; expectSuccess = false }

    suspend fun request(method: HttpMethod, path: String, body: String? = null, headers: Map<String, String> = emptyMap()): String {
        val response = client.request("$base$path") {
            this.method = method
            headers.forEach { (k, v) -> header(k, v) }
            if (body != null) setBody(TextContent(body, ContentType.Application.Json))
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) throw ApiException(response.status.value, text.take(200).ifBlank { response.status.description })
        return text
    }

    private suspend inline fun <reified T> get(path: String): T = AbsJson.decodeFromString(request(HttpMethod.Get, path))
    private suspend inline fun <reified B> send(method: HttpMethod, path: String, body: B): String = request(method, path, AbsJson.encodeToString(body))

    suspend fun getRaw(path: String): String = request(HttpMethod.Get, path)
    suspend fun postRaw(path: String): String = request(HttpMethod.Post, path)

    /** Untyped call for editing and administration. Endpoints that answer plain "OK" give [JsonNull]. */
    suspend fun call(method: String, path: String, body: JsonElement? = null): JsonElement {
        val text = request(HttpMethod.parse(method), path, body?.toString())
        return if (text.startsWith("{") || text.startsWith("[")) AbsJson.parseToJsonElement(text) else JsonNull
    }
    fun query(value: String) = enc(value)

    /** Streams a file to [out] without holding it in memory. */
    suspend fun download(path: String, out: java.io.OutputStream) = withContext(Dispatchers.IO) {
        http.newCall(okhttp3.Request.Builder().url("$base$path").build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiException(r.code, r.message)
            r.body.byteStream().copyTo(out)
        }
        Unit
    }

    /** Multipart upload. File bodies are streamed from their sources. */
    suspend fun upload(path: String, fields: Map<String, String>, files: List<UploadPart>): Unit = withContext(Dispatchers.IO) {
        val body = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
        fields.forEach { (k, v) -> body.addFormDataPart(k, v) }
        files.forEach { f ->
            body.addFormDataPart(f.field, f.name, object : okhttp3.RequestBody() {
                override fun contentType() = "application/octet-stream".toMediaType()
                override fun contentLength() = f.size
                override fun writeTo(sink: okio.BufferedSink) { f.open().use { sink.writeAll(it.source()) } }
            })
        }
        // A large upload can take far longer than the client's usual write timeout.
        val client = http.newBuilder().writeTimeout(0, java.util.concurrent.TimeUnit.SECONDS).readTimeout(10, java.util.concurrent.TimeUnit.MINUTES).build()
        client.newCall(okhttp3.Request.Builder().url("$base$path").post(body.build()).build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiException(r.code, r.body.string().take(200).ifBlank { r.message })
        }
    }

    suspend fun status(): ServerStatus = get("/status")
    suspend fun login(username: String, password: String): LoginResponse = AbsJson.decodeFromString(
        request(HttpMethod.Post, "/login", buildJsonObject { put("username", username); put("password", password) }.toString(), mapOf("x-return-tokens" to "true")),
    )
    suspend fun refresh(refreshToken: String): LoginResponse =
        AbsJson.decodeFromString(request(HttpMethod.Post, "/auth/refresh", headers = mapOf("x-refresh-token" to refreshToken)))
    suspend fun logout(refreshToken: String?) { request(HttpMethod.Post, "/logout", headers = refreshToken?.let { mapOf("x-refresh-token" to it) } ?: emptyMap()) }

    suspend fun me(): User = get("/api/me")
    suspend fun libraries(): List<Library> = get<LibrariesResponse>("/api/libraries").libraries
    suspend fun items(libraryId: String, page: Int, limit: Int, sort: String, desc: Boolean, filter: String?, collapseSeries: Boolean): ItemsPage =
        get(buildString {
            append("/api/libraries/$libraryId/items?limit=$limit&page=$page&sort=${enc(sort)}&desc=${if (desc) 1 else 0}")
            if (filter != null) append("&filter=${enc(filter)}")
            if (collapseSeries) append("&collapseseries=1")
            append("&minified=1&include=rssfeed,numEpisodesIncomplete")
        })
    suspend fun personalized(libraryId: String): List<Shelf> = get("/api/libraries/$libraryId/personalized?include=numEpisodesIncomplete")
    suspend fun filterData(libraryId: String): FilterData = get("/api/libraries/$libraryId/filterdata")
    suspend fun search(libraryId: String, q: String): SearchResults = get("/api/libraries/$libraryId/search?q=${enc(q)}&limit=12")
    suspend fun item(id: String): LibraryItem = get("/api/items/$id?expanded=1&include=progress,rssfeed")
    suspend fun series(libraryId: String, page: Int = 0, limit: Int = 100): SeriesPage = get("/api/libraries/$libraryId/series?limit=$limit&page=$page&sort=name")
    suspend fun authors(libraryId: String): List<Author> = get<AuthorsResponse>("/api/libraries/$libraryId/authors").authors
    suspend fun author(id: String): Author = get("/api/authors/$id?include=items")
    suspend fun collections(libraryId: String): List<BookCollection> = get<CollectionsPage>("/api/libraries/$libraryId/collections?limit=0").results
    suspend fun collection(id: String): BookCollection = get("/api/collections/$id")
    suspend fun playlists(libraryId: String): List<Playlist> = get<PlaylistsPage>("/api/libraries/$libraryId/playlists?limit=0").results
    suspend fun playlist(id: String): Playlist = get("/api/playlists/$id")
    suspend fun recentEpisodes(libraryId: String, page: Int = 0): RecentEpisodes = get("/api/libraries/$libraryId/recent-episodes?limit=50&page=$page")

    suspend fun createPlaylist(libraryId: String, name: String, itemId: String, episodeId: String?): Playlist = AbsJson.decodeFromString(
        request(HttpMethod.Post, "/api/playlists", buildJsonObject {
            put("libraryId", libraryId); put("name", name)
            putJsonArray("items") { addJsonObject { put("libraryItemId", itemId); episodeId?.let { put("episodeId", it) } } }
        }.toString()),
    )
    suspend fun addToPlaylist(playlistId: String, itemId: String, episodeId: String?) {
        request(HttpMethod.Post, "/api/playlists/$playlistId/item", buildJsonObject { put("libraryItemId", itemId); episodeId?.let { put("episodeId", it) } }.toString())
    }
    suspend fun removeFromPlaylist(playlistId: String, itemId: String, episodeId: String?) {
        request(HttpMethod.Delete, "/api/playlists/$playlistId/item/$itemId" + (episodeId?.let { "/$it" } ?: ""))
    }

    suspend fun play(itemId: String, episodeId: String?, body: PlayRequest): PlaybackSession =
        AbsJson.decodeFromString(send(HttpMethod.Post, "/api/items/$itemId/play" + (episodeId?.let { "/$it" } ?: ""), body))
    suspend fun syncSession(id: String, payload: SyncPayload) { send(HttpMethod.Post, "/api/session/$id/sync", payload) }
    suspend fun closeSession(id: String, payload: SyncPayload?) {
        request(HttpMethod.Post, "/api/session/$id/close", payload?.let { AbsJson.encodeToString(it) })
    }
    suspend fun syncLocalSession(session: LocalSession) { send(HttpMethod.Post, "/api/session/local", session) }

    suspend fun updateProgress(itemId: String, episodeId: String?, update: ProgressUpdate) {
        send(HttpMethod.Patch, "/api/me/progress/$itemId" + (episodeId?.let { "/$it" } ?: ""), update)
    }
    suspend fun deleteProgress(progressId: String) { request(HttpMethod.Delete, "/api/me/progress/$progressId") }
    suspend fun removeFromContinueListening(progressId: String) { request(HttpMethod.Get, "/api/me/progress/$progressId/remove-from-continue-listening") }

    suspend fun createBookmark(itemId: String, time: Int, title: String) { bookmark(HttpMethod.Post, itemId, time, title) }
    suspend fun renameBookmark(itemId: String, time: Int, title: String) { bookmark(HttpMethod.Patch, itemId, time, title) }
    private suspend fun bookmark(method: HttpMethod, itemId: String, time: Int, title: String) {
        request(method, "/api/me/item/$itemId/bookmark", buildJsonObject { put("time", time); put("title", title) }.toString())
    }
    suspend fun deleteBookmark(itemId: String, time: Int) { request(HttpMethod.Delete, "/api/me/item/$itemId/bookmark/$time") }

    suspend fun listeningStats(): ListeningStats = get("/api/me/listening-stats")
    suspend fun yearStats(year: Int): YearStats = get("/api/me/stats/year/$year")

    suspend fun sendEbook(itemId: String, device: String) {
        request(HttpMethod.Post, "/api/emails/send-ebook-to-device", buildJsonObject { put("libraryItemId", itemId); put("deviceName", device) }.toString())
    }
    suspend fun setEbookStatus(itemId: String, fileIno: String) { request(HttpMethod.Patch, "/api/items/$itemId/ebook/$fileIno/status") }
    suspend fun openFeed(itemId: String, body: RssFeedRequest) { send(HttpMethod.Post, "/api/feeds/item/$itemId/open", body) }
    suspend fun closeFeed(feedId: String) { request(HttpMethod.Post, "/api/feeds/$feedId/close") }

    suspend fun searchPodcasts(term: String): List<PodcastSearchResult> = get("/api/search/podcast?term=${enc(term)}")
    suspend fun podcastFeed(rssFeed: String): JsonObject =
        AbsJson.decodeFromString(request(HttpMethod.Post, "/api/podcasts/feed", buildJsonObject { put("rssFeed", rssFeed) }.toString()))
    suspend fun createPodcast(body: JsonObject): LibraryItem = AbsJson.decodeFromString(request(HttpMethod.Post, "/api/podcasts", body.toString()))
    suspend fun downloadEpisodes(itemId: String, episodes: JsonArray) { request(HttpMethod.Post, "/api/podcasts/$itemId/download-episodes", episodes.toString()) }

    fun coverUrl(itemId: String, width: Int = 400) = "$base/api/items/$itemId/cover?width=$width&format=webp"
    fun authorImageUrl(authorId: String) = "$base/api/authors/$authorId/image?width=300&format=webp"
    fun absolute(path: String) = if (path.startsWith("http")) path else base + path

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
