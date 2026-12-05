package org.abs.app.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.google.common.collect.ImmutableList
import kotlinx.serialization.json.jsonObject
import org.abs.app.Graph
import org.abs.model.*
import org.abs.network.AbsJson

/**
 * Android Auto tree: Continue, Recent, Downloads, Libraries -> authors/series/collections/books.
 * Ids are '|' separated; playable ones start with "play".
 */
class BrowseTree(private val graph: Graph) {
    fun root() = folder("root", "Audiobookshelf")

    private fun folder(id: String, title: String) = MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false).build()).build()

    private fun playable(itemId: String, episodeId: String?, title: String, author: String): MediaItem {
        // Cover URLs need credentials that other apps don't have, so only local art is passed on.
        return MediaItem.Builder().setMediaId("play|$itemId|${episodeId.orEmpty()}")
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(author).setIsBrowsable(false).setIsPlayable(true).build()).build()
    }

    private fun book(i: LibraryItem) =
        if (i.mediaType == "podcast" && i.recentEpisode == null) folder("podcast|${i.id}", i.title)
        else playable(i.id, i.recentEpisode?.id, i.recentEpisode?.title ?: i.title, i.author)

    suspend fun page(parentId: String, page: Int, size: Int): ImmutableList<MediaItem> {
        val all = runCatching { children(parentId) }.getOrElse { graph.log("WARN", "auto", "Browse failed: ${it.message}"); emptyList() }
        val from = (page.toLong() * size).coerceAtMost(all.size.toLong()).toInt()
        return ImmutableList.copyOf(all.subList(from, (from.toLong() + size).coerceAtMost(all.size.toLong()).toInt()))
    }

    private suspend fun libraries() = graph.session()?.repo?.libraries()?.value.orEmpty()

    private suspend fun shelfItems(shelfId: String): List<MediaItem> {
        val repo = graph.session()?.repo ?: return emptyList()
        return libraries().flatMap { lib ->
            repo.shelves(lib.id).value.filter { it.id == shelfId }.flatMap { shelf ->
                shelf.entities.mapNotNull { runCatching { AbsJson.decodeFromJsonElement(LibraryItem.serializer(), it.jsonObject) }.getOrNull() }
            }
        }.filter { it.hasAudio }.map(::book)
    }

    suspend fun children(id: String): List<MediaItem> {
        val parts = id.split('|')
        val settings = graph.settings.value
        if (parts[0] == "downloads") return graph.downloads.allLocal().filter { it.tracks.isNotEmpty() }.map { playable(it.itemId, it.episodeId, it.title, it.author) }
        val repo = graph.session()?.repo ?: return emptyList()
        return when (parts[0]) {
            "root" -> listOf(folder("continue", "Continue"), folder("recent", "Recently added"), folder("downloads", "Downloads"), folder("libraries", "Libraries"))
            "continue" -> shelfItems("continue-listening")
            "recent" -> shelfItems("recently-added")
            "libraries" -> libraries().map { folder("library|${it.id}|${it.mediaType}", it.name) }
            "library" -> if (parts[2] == "podcast") allItems(parts[1]).map(::book) else listOf(
                folder("authors|${parts[1]}", "Authors"), folder("serieslist|${parts[1]}", "Series"),
                folder("collections|${parts[1]}", "Collections"), folder("books|${parts[1]}", "Books"),
            )
            "books" -> {
                val items = allItems(parts[1])
                val letter = parts.getOrNull(2)
                val groups = groupByInitial(items, settings.autoGroupingLimit) { it.title }
                when {
                    letter != null -> groups?.get(letter).orEmpty().map(::book)
                    groups != null -> groups.keys.map { folder("books|${parts[1]}|$it", it) }
                    else -> items.map(::book)
                }
            }
            "authors" -> repo.authors(parts[1]).value.map { folder("author|${it.id}", it.name) }
            "author" -> repo.author(parts[1]).value.libraryItems.map(::book)
            "serieslist" -> repo.series(parts[1]).value.results.map { folder("series|${parts[1]}|${it.id}", it.name) }
            "series" -> {
                val books = repo.series(parts[1]).value.results.firstOrNull { it.id == parts[2] }?.books.orEmpty()
                sortBySequence(books, settings.autoSeriesDescending) { it.media.metadata.seriesName?.substringAfterLast('#', "")?.trim() }.map(::book)
            }
            "collections" -> repo.collections(parts[1]).value.map { folder("collection|${it.id}", it.name) }
            "collection" -> repo.collection(parts[1]).value.books.map(::book)
            "podcast" -> repo.item(parts[1]).value.let { podcast ->
                podcast.media.episodes.sortedByDescending { it.publishedAt ?: 0 }.map { playable(podcast.id, it.id, it.title, podcast.title) }
            }
            else -> emptyList()
        }
    }

    private suspend fun org.abs.app.data.Repository.collection(id: String) = org.abs.app.data.Loaded(api.collection(id), false)

    private suspend fun allItems(libraryId: String): List<LibraryItem> {
        val repo = graph.session()?.repo ?: return emptyList()
        val out = mutableListOf<LibraryItem>()
        var page = 0
        do {
            val result = repo.items(libraryId, page++, "media.metadata.title", false, null, false).value
            out += result.results
        } while (result.results.isNotEmpty() && out.size < result.total && page < 40)
        return out
    }

    suspend fun search(query: String): List<MediaItem> {
        val local = graph.downloads.allLocal().filter { it.title.contains(query, true) || it.author.contains(query, true) }
            .map { playable(it.itemId, it.episodeId, it.title, it.author) }
        val repo = graph.session()?.repo ?: return local
        val remote = runCatching { libraries().flatMap { repo.search(it.id, query).let { r -> r.book + r.podcast } }.map { book(it.libraryItem) } }.getOrDefault(emptyList())
        return (local + remote).distinctBy { it.mediaId }
    }

    suspend fun resumeId(): String? = shelfItems("continue-listening").firstOrNull()?.mediaId

    companion object {
        fun parsePlayable(id: String?): Pair<String, String?>? {
            val parts = id?.split('|') ?: return null
            if (parts.size != 3 || parts[0] != "play" || parts[1].isEmpty()) return null
            return parts[1] to parts[2].ifEmpty { null }
        }
    }
}
