package org.abs.model

import kotlinx.serialization.Serializable

@Serializable data class LocalTrack(val index: Int, val title: String, val path: String, val duration: Double, val size: Long = 0, val mimeType: String = "")

/** A downloaded book or episode. Paths are file paths or content:// URIs. */
@Serializable data class LocalItem(
    val itemId: String, val episodeId: String? = null, val libraryId: String = "", val mediaType: String = "book",
    val title: String, val author: String = "", val duration: Double = 0.0, val tracks: List<LocalTrack> = emptyList(),
    val chapters: List<Chapter> = emptyList(), val coverPath: String? = null, val ebookPath: String? = null,
    val ebookFormat: String? = null, val podcastTitle: String? = null,
) {
    val key: String get() = progressKey(itemId, episodeId)
    val size: Long get() = tracks.sumOf { it.size }
    fun reordered(from: Int, to: Int): LocalItem {
        if (from !in tracks.indices || to !in tracks.indices) return this
        val list = tracks.toMutableList().apply { add(to, removeAt(from)) }
        return copy(tracks = list.mapIndexed { i, t -> t.copy(index = i + 1) })
    }
}

/** One file to fetch. [name] is already safe to use on disk. */
data class PlannedFile(val url: String, val name: String, val size: Long, val kind: Kind) { enum class Kind { AUDIO, EBOOK, COVER } }

fun planDownload(item: LibraryItem, episodeId: String?): List<PlannedFile> {
    val files = mutableListOf<PlannedFile>()
    fun fileUrl(ino: String) = "/api/items/${item.id}/file/$ino/download"
    val tracks = if (episodeId != null) listOfNotNull(item.media.episodes.firstOrNull { it.id == episodeId }?.audioTrack) else item.media.tracks
    tracks.forEachIndexed { i, t ->
        val ino = t.ino.ifEmpty { t.contentUrl.substringAfterLast('/') }
        val name = safeFileName(t.metadata?.filename?.ifEmpty { null } ?: t.title.ifEmpty { "track${i + 1}" })
        files += PlannedFile(fileUrl(ino), "%03d-%s".format(i + 1, name), t.metadata?.size ?: 0, PlannedFile.Kind.AUDIO)
    }
    if (episodeId == null) item.media.ebookFile?.let {
        files += PlannedFile(fileUrl(it.ino), "ebook." + it.ebookFormat.lowercase().filter(Char::isLetterOrDigit), it.metadata?.size ?: 0, PlannedFile.Kind.EBOOK)
    }
    if (item.media.coverPath != null) files += PlannedFile("/api/items/${item.id}/cover?raw=1", "cover.img", 0, PlannedFile.Kind.COVER)
    return files
}
