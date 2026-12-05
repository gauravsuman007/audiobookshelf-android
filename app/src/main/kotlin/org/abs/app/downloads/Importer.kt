package org.abs.app.downloads

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.abs.app.graph
import org.abs.model.*

/**
 * Adds books already on the device (including the old app's downloads) without copying them.
 * Folders that match a server title exactly are linked to it; the rest stay local-only.
 */
suspend fun importFolder(context: Context, tree: Uri): Pair<Int, Int> = withContext(Dispatchers.IO) {
    val session = context.graph.session() ?: return@withContext 0 to 0
    var linked = 0
    var unlinked = 0
    suspend fun visit(folder: DocumentFile, depth: Int) {
        val children = folder.listFiles()
        val files = children.filter { it.isFile }.associateBy { it.name.orEmpty() }
        scanFolder(folder.name ?: "Book", files.keys.toList())?.let { found ->
            val remote = runCatching {
                session.repo.libraries().value.flatMap { session.repo.search(it.id, found.name.substringAfter(" - ")).book }.map { it.libraryItem }
            }.getOrDefault(emptyList()).distinctBy { it.id }
            val match = matchByTitle(found.name, remote.map { it.id to it.title })?.let { id -> remote.first { it.id == id } }
            val tracks = found.audio.mapIndexed { i, name ->
                val doc = files.getValue(name)
                val seconds = runCatching {
                    // Not AutoCloseable before API 29.
                    val r = MediaMetadataRetriever()
                    try { r.setDataSource(context, doc.uri); (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0) / 1000.0 } finally { r.release() }
                }.getOrDefault(0.0)
                LocalTrack(i + 1, name, doc.uri.toString(), seconds, doc.length(), doc.type.orEmpty())
            }
            context.graph.downloads.addImported(session.repo.scope, LocalItem(
                itemId = match?.id ?: (LOCAL_ONLY_PREFIX + Integer.toHexString(folder.uri.toString().hashCode())),
                libraryId = match?.libraryId.orEmpty(), title = match?.title ?: found.name, author = match?.author.orEmpty(),
                duration = tracks.sumOf { it.duration }, tracks = tracks, coverPath = null,
                ebookPath = found.ebook?.let { files.getValue(it).uri.toString() }, ebookFormat = found.ebook?.substringAfterLast('.'),
            ))
            if (match != null) linked++ else unlinked++
        }
        if (depth < 4) children.filter { it.isDirectory }.forEach { visit(it, depth + 1) }
    }
    DocumentFile.fromTreeUri(context, tree)?.let { visit(it, 0) }
    linked to unlinked
}
