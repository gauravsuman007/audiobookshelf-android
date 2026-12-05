package org.abs.app.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import org.abs.model.*
import org.abs.network.AbsApi
import org.abs.network.AbsJson
import org.abs.network.ApiException
import java.io.IOException

/** A value plus whether it came from the offline cache. */
data class Loaded<T>(val value: T, val stale: Boolean)

/** Offline-first access for one signed-in connection. */
class Repository(val scope: String, val api: AbsApi, private val dao: AbsDao, private val now: () -> Long = System::currentTimeMillis) {

    private suspend fun <T> cached(key: String, serializer: KSerializer<T>, fetch: suspend () -> T): Loaded<T> = try {
        val value = fetch()
        dao.putCache(CacheRow(scope, key, AbsJson.encodeToString(serializer, value), now()))
        Loaded(value, false)
    } catch (e: IOException) {
        Loaded(readCache(key, serializer) ?: throw e, true)
    } catch (e: ApiException) {
        if (e.status < 500) throw e
        Loaded(readCache(key, serializer) ?: throw e, true)
    }

    private suspend fun <T> readCache(key: String, serializer: KSerializer<T>): T? =
        dao.cache(scope, key)?.let { runCatching { AbsJson.decodeFromString(serializer, it) }.getOrNull() }

    suspend fun libraries() = cached("libraries", ListSerializer(Library.serializer())) { api.libraries() }
    suspend fun shelves(lib: String) = cached("shelves:$lib", ListSerializer(Shelf.serializer())) { api.personalized(lib) }
    suspend fun items(lib: String, page: Int, sort: String, desc: Boolean, filter: String?, collapse: Boolean) =
        cached("items:$lib:$page:$sort:$desc:$filter:$collapse", ItemsPage.serializer()) { api.items(lib, page, PAGE, sort, desc, filter, collapse) }
    suspend fun item(id: String) = cached("item:$id", LibraryItem.serializer()) { api.item(id).also { it.userMediaProgress?.let { p -> merge(p) } } }
    suspend fun series(lib: String) = cached("series:$lib", SeriesPage.serializer()) { api.series(lib, 0, SERIES_LIMIT) }
    suspend fun authors(lib: String) = cached("authors:$lib", ListSerializer(Author.serializer())) { api.authors(lib) }
    suspend fun author(id: String) = cached("author:$id", Author.serializer()) { api.author(id) }
    suspend fun collections(lib: String) = cached("collections:$lib", ListSerializer(BookCollection.serializer())) { api.collections(lib) }
    suspend fun playlists(lib: String) = cached("playlists:$lib", ListSerializer(Playlist.serializer())) { api.playlists(lib) }
    suspend fun recentEpisodes(lib: String) = cached("recent:$lib", RecentEpisodes.serializer()) { api.recentEpisodes(lib) }
    suspend fun filterData(lib: String) = cached("filters:$lib", FilterData.serializer()) { api.filterData(lib) }
    suspend fun stats() = cached("stats", ListeningStats.serializer()) { api.listeningStats() }
    suspend fun me() = cached("me", User.serializer()) { api.me().copy(token = null, accessToken = null, refreshToken = null) }

    suspend fun search(lib: String, query: String): SearchResults = try {
        api.search(lib, query)
    } catch (e: IOException) {
        val local = dao.searchCachedItems(scope, query).mapNotNull { runCatching { AbsJson.decodeFromString<LibraryItem>(it) }.getOrNull() }
            .filter { it.title.contains(query, true) || it.author.contains(query, true) }
        SearchResults(book = local.filter { it.mediaType == "book" }.map { SearchItem(it) }, podcast = local.filter { it.mediaType == "podcast" }.map { SearchItem(it) })
    }

    // ---- progress

    fun progressFlow(): Flow<Map<String, MediaProgress>> = dao.progressFlow(scope).map { rows -> rows.associate { it.key to decode(it) } }
    suspend fun progress(itemId: String, episodeId: String?): MediaProgress? = dao.progress(scope, progressKey(itemId, episodeId))?.let(::decode)
    private fun decode(row: ProgressRow) = AbsJson.decodeFromString(MediaProgress.serializer(), row.json)

    private suspend fun store(p: MediaProgress, dirty: Boolean) = dao.putProgress(
        ProgressRow(scope, progressKey(p.libraryItemId, p.episodeId), AbsJson.encodeToString(MediaProgress.serializer(), p), p.lastUpdate, dirty),
    )

    /** Applies a server record unless the local one is newer. */
    suspend fun merge(server: MediaProgress): Boolean {
        val wins = serverProgressWins(progress(server.libraryItemId, server.episodeId), server)
        if (wins) store(server, false)
        return wins
    }

    suspend fun saveLocalProgress(itemId: String, episodeId: String?, current: Double, duration: Double, finished: Boolean? = null) {
        val old = progress(itemId, episodeId)
        val done = finished ?: isNearEnd(current, duration)
        val length = if (duration > 0) duration else old?.duration ?: 0.0
        store(
            (old ?: MediaProgress(libraryItemId = itemId, episodeId = episodeId, startedAt = now())).copy(
                currentTime = current, duration = length, progress = if (done) 1.0 else progressOf(current, length),
                isFinished = done, lastUpdate = now(), finishedAt = if (done) old?.finishedAt ?: now() else null,
            ), dirty = true,
        )
    }

    suspend fun saveEbookProgress(itemId: String, location: String, fraction: Double) {
        val old = progress(itemId, null) ?: MediaProgress(libraryItemId = itemId, startedAt = now())
        store(old.copy(ebookLocation = location, ebookProgress = fraction, lastUpdate = now()), true)
        flush()
    }

    suspend fun setFinished(itemId: String, episodeId: String?, finished: Boolean) {
        val old = progress(itemId, episodeId)
        saveLocalProgress(itemId, episodeId, if (finished) old?.duration ?: 0.0 else 0.0, old?.duration ?: 0.0, finished)
        flush()
    }

    suspend fun discardProgress(itemId: String, episodeId: String?) {
        progress(itemId, episodeId)?.id?.takeIf { it.isNotEmpty() }?.let { api.deleteProgress(it) }
        dao.deleteProgress(scope, progressKey(itemId, episodeId))
    }

    suspend fun refreshProgress() { api.me().mediaProgress.forEach { merge(it) } }

    suspend fun queueSession(s: LocalSession) = dao.putPending(PendingSessionRow(s.id, scope, AbsJson.encodeToString(LocalSession.serializer(), s)))

    /**
     * Sends queued offline sessions and unsent progress. Stops quietly when the network is down;
     * anything not acknowledged stays queued.
     */
    suspend fun flush(): Boolean {
        return try {
            dao.pending(scope).forEach { row ->
                sendOrDrop { api.syncLocalSession(AbsJson.decodeFromString(LocalSession.serializer(), row.json)) }
                dao.deletePending(row.id)
            }
            dao.dirtyProgress(scope).filterNot { isLocalOnly(it.key) }.forEach { row ->
                val p = decode(row)
                sendOrDrop { api.updateProgress(p.libraryItemId, p.episodeId, ProgressUpdate(
                    isFinished = p.isFinished, currentTime = p.currentTime, progress = p.progress, duration = p.duration.takeIf { it > 0 },
                    ebookLocation = p.ebookLocation, ebookProgress = p.ebookProgress, lastUpdate = p.lastUpdate,
                )) }
                // Only clear the flag if nothing newer was written while sending.
                if (dao.progress(scope, row.key)?.lastUpdate == row.lastUpdate) dao.putProgress(row.copy(dirty = false))
            }
            true
        } catch (e: IOException) { false } catch (e: ApiException) { false }
    }

    /** A record the server rejects for good (item deleted, bad data) must not block the queue. */
    private suspend fun sendOrDrop(send: suspend () -> Unit) {
        try { send() } catch (e: ApiException) { if (e.status !in listOf(400, 404, 422)) throw e }
    }

    suspend fun addHistory(itemId: String, episodeId: String?, event: String, position: Double) =
        dao.addHistory(HistoryRow(scope = scope, key = progressKey(itemId, episodeId), event = event, position = position, at = now()))
    suspend fun history(itemId: String, episodeId: String?) = dao.history(scope, progressKey(itemId, episodeId))

    companion object { const val PAGE = 50
        /** Unlike collections and playlists, the series endpoint returns nothing for limit=0. */
        const val SERIES_LIMIT = 10_000 }
}
