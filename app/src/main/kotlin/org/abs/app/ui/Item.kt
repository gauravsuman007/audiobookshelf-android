package org.abs.app.ui

import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.background
import androidx.compose.animation.scaleOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.launch
import org.abs.app.downloads.DownloadState
import org.abs.app.graph
import org.abs.model.*

fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.2f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1L shl 20).toDouble())
    else -> "${bytes / 1024} KB"
}

fun formatDate(ms: Long): String = java.text.DateFormat.getDateInstance().format(java.util.Date(ms))

@Composable
private fun Expandable(html: String) {
    var open by remember { mutableStateOf(false) }
    Text(AnnotatedString.fromHtml(html), Modifier.animateContentSize(Motion.page()), maxLines = if (open) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis)
    TextButton({ open = !open }) { Text(if (open) tr("LabelReadLess", "Read less") else tr("LabelReadMore", "Read more")) }
}

/** The cover, large and in its own shape, over a blurred copy of itself. */
@Composable
internal fun CoverHeader(model: Any?, title: String, onClick: () -> Unit = {}) {
    val screen = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
    val height = (screen * 0.52f).coerceIn(200f, 520f).dp
    Box(Modifier.fillMaxWidth().height(height).clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp)), Alignment.Center) {
        Backdrop(model, Modifier.matchParentSize())
        ArtCover(model, title, Modifier.fillMaxSize().padding(12.dp), Modifier.shadow(12.dp, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).combined(onClick))
    }
}

@Composable
internal fun Fact(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label.uppercase(), Modifier.width(112.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    }
}

/** Author, series, the other facts and the description. */
@Composable
internal fun Details(item: LibraryItem, episode: Episode?, nav: Nav) {
    val meta = item.media.metadata
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val duration = episode?.duration ?: item.media.duration
        if (meta.authors.isNotEmpty()) Row(Modifier.fillMaxWidth()) {
            Text(tr("LabelAuthor", "Author").uppercase(), Modifier.width(112.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                meta.authors.forEach { a ->
                    Text(a.name, Modifier.combined({ nav.go("author/${a.id}") }), style = MaterialTheme.typography.bodyMedium, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)
                }
            }
        }
        val series = seriesRefs(meta)
        if (series.isNotEmpty()) Row(Modifier.fillMaxWidth()) {
            Text(tr("LabelSeries", "Series").uppercase(), Modifier.width(112.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                series.forEach { s ->
                    Text(s.name + s.sequence?.let { " #$it" }.orEmpty(), Modifier.combined({ nav.go("series/${s.id}") }),
                        style = MaterialTheme.typography.bodyMedium, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)
                }
            }
        }
        listOfNotNull(
            meta.narrators.takeIf { it.isNotEmpty() }?.let { tr("LabelNarrators", "Narrators") to it.joinToString() },
            meta.seriesName?.takeIf { it.isNotEmpty() && seriesRefs(meta).isEmpty() }?.let { tr("LabelSeries", "Series") to it },
            meta.genres.takeIf { it.isNotEmpty() }?.let { tr("LabelGenres", "Genres") to it.joinToString() },
            item.media.tags.takeIf { it.isNotEmpty() }?.let { tr("LabelTags", "Tags") to it.joinToString() },
            meta.publishedYear?.let { tr("LabelPublishYear", "Published") to it },
            episode?.publishedAt?.let { tr("LabelPubDate", "Published") to formatDate(it) },
            duration.takeIf { it > 0 }?.let { tr("LabelDuration", "Duration") to formatLength(it) },
            (episode?.size ?: item.size.takeIf { it > 0 } ?: item.media.size).takeIf { it > 0 }?.let { tr("LabelSize", "Size") to formatSize(it) },
        ).forEach { (label, value) -> Fact(label, value) }
        (episode?.description ?: meta.description)?.takeIf { it.isNotBlank() }?.let { Expandable(it) }
    }
}

@Composable
fun ItemScreen(id: String, episodeId: String?, nav: Nav) {
    val context = LocalContext.current
    val graph = context.graph
    val session = graph.session() ?: return
    val repo = session.repo
    val scope = rememberCoroutineScope()
    val state by load(id) { repo.item(id) }
    val me by load(Unit) { repo.me() }
    val progress = progressMap()
    val downloads by remember { graph.downloads.all }.collectAsState(emptyList())
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) }
    var fullCover by remember { mutableStateOf(false) }

    fun act(block: suspend () -> Unit) { scope.launch { try { block(); refreshSignal.value++ } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { message.value = e.message } } }
    fun play(episode: String?, at: Double? = null) = scope.launch { startPlayback(nav, graph, id, episode) { graph.player.play(id, episode, at) } }

    var pendingDownload by remember { mutableStateOf<Pair<LibraryItem, String?>?>(null) }
    val prefs = context.getSharedPreferences("download-folders", 0)
    fun download(item: LibraryItem, episode: String?, folder: String?) = act {
        withCellularCheck(graph, true) {
            graph.downloads.enqueue(repo.scope, item, episode, folder, graph.settings.value.downloadCellular != CellularPolicy.NEVER)
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val (item, episode) = pendingDownload ?: return@rememberLauncherForActivityResult
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            prefs.edit().putString(item.mediaType, uri.toString()).apply()
            download(item, episode, uri.toString())
        }
    }

    // While the record loads, the page already shows the cover it is growing out of.
    if (state == LoadState.Busy) Column {
        BackBar("", nav::back)
        Box(Modifier.padding(16.dp)) { CoverHeader(coverUrl(id), "") }
    }
    else Content(state) { item ->
        val episode = item.media.episodes.firstOrNull { it.id == episodeId }
        val meta = item.media.metadata
        val key = progressKey(item.id, episodeId)
        val mine = progress[key]
        val local = downloads.firstOrNull { it.key == key && it.scope == repo.scope }
        val title = episode?.title ?: item.title
        val permissions = (me as? LoadState.Ready)?.value?.permissions ?: Permissions()
        val canPlay = if (item.mediaType == "podcast") episode?.audioTrack != null else item.media.tracks.isNotEmpty() || item.media.numTracks > 0

        val chaptersOpen = remember { mutableStateOf(false) }
        val tracksOpen = remember { mutableStateOf(false) }
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                BackBar("", nav::back)
            }
            item {
                Column(Modifier.padding(16.dp), Arrangement.spacedBy(6.dp)) {
                    CoverHeader(coverUrl(item.id), title) { fullCover = true }
                    Text(title, Modifier.fillMaxWidth(), style = MaterialTheme.typography.headlineSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    meta.subtitle?.let { Text(it, Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
                    if (episode != null) TextButton({ nav.go("item/${item.id}") }) { Text(item.title) }
                    if (meta.authors.isEmpty() && item.author.isNotEmpty()) Text(item.author, Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    if (item.isMissing || item.isInvalid) Text(tr("LabelMissing", "This item is missing on the server"), color = MaterialTheme.colorScheme.error)
                    // One row as in the original: a wide main action, then download and "more".
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
                        val next = if (item.mediaType == "podcast" && episode == null)
                            item.media.episodes.sortedBy { it.publishedAt ?: 0 }.firstOrNull { progress[progressKey(item.id, it.id)]?.isFinished != true } else null
                        if (canPlay || next != null) Button({ play(next?.id ?: episodeId) }, Modifier.weight(1f).height(48.dp), shape = shape) {
                            Icon(Icons.Filled.PlayArrow, null)
                            Text(if (next != null) tr("ButtonNextEpisode", "Next episode") else if (local?.state == DownloadState.DONE) tr("ButtonPlay", "Play") else tr("ButtonStream", "Stream"), maxLines = 1)
                        }
                        if (item.hasEbook && episodeId == null) OutlinedButton({ nav.go("reader/${item.id}") },
                            if (canPlay) Modifier.height(48.dp) else Modifier.weight(1f).height(48.dp), shape = shape) { Text(tr("ButtonRead", "Read")) }
                        if (!canPlay && next == null && !item.hasEbook) Spacer(Modifier.weight(1f))
                        if (canPlay || item.hasEbook && item.mediaType == "book") when (local?.state) {
                            null, DownloadState.FAILED -> FilledTonalIconButton({
                                val folder = prefs.getString(item.mediaType, null)
                                if (folder == null && prefs.getBoolean("use-folder", false)) { pendingDownload = item to episodeId; folderPicker.launch(null) }
                                else download(item, episodeId, folder)
                            }, Modifier.size(48.dp), shape = shape) { Icon(if (local == null) Icons.Filled.Download else Icons.Filled.Refresh, if (local == null) tr("ButtonDownload", "Download") else tr("ButtonRetry", "Retry download")) }
                            DownloadState.DONE -> FilledTonalIconButton({ nav.go("local/${nav.enc(repo.scope)}/${nav.enc(key)}") }, Modifier.size(48.dp), shape = shape) { Icon(Icons.Filled.DownloadDone, tr("ButtonLocalFiles", "Local files")) }
                            else -> TextButton({ nav.go("downloads") }) { Text("${if (local.totalBytes > 0) local.doneBytes * 100 / local.totalBytes else 0}%") }
                        }
                        FilledTonalIconButton({ menu = true }, Modifier.size(48.dp), shape = shape) { Icon(Icons.Filled.MoreVert, tr("LabelMore", "More")) }
                    }
                    mine?.takeIf { it.isFinished || it.progress > 0 }?.let {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth().padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("${tr("LabelYourProgress", "Your progress")}: ${if (it.isFinished) 100 else (it.progress * 100).toInt()}%", style = MaterialTheme.typography.titleSmall)
                                Text(if (it.isFinished) "${tr("LabelFinished", "Finished")} ${it.finishedAt?.let(::formatDate).orEmpty()}"
                                    else "${formatLength(it.duration - it.currentTime)} remaining", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    Details(item, episode, nav)
                }
            }
            if (item.mediaType == "podcast" && episode == null) episodes(item, nav, progress, onPlay = { play(it) })
            if (episode == null && item.media.chapters.isNotEmpty()) section("HeaderChapters", "Chapters", item.media.chapters, chaptersOpen, { it.title }, { formatClock((it.start * 1000).toLong()) }) { play(null, it.start) }
            if (episode == null && item.media.tracks.isNotEmpty()) section("HeaderAudioTracks", "Tracks", item.media.tracks, tracksOpen, { it.metadata?.filename ?: it.title }, { formatClock((it.duration * 1000).toLong()) }) { play(null, it.startOffset) }
            val ebooks = item.libraryFiles.filter { it.fileType == "ebook" }
            if (episode == null && ebooks.isNotEmpty()) {
                item { Text(tr("HeaderEbookFiles", "Ebook files"), Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium) }
                items(ebooks) { f ->
                    Row2(f.metadata?.filename.orEmpty(), if (f.isSupplementary == true) "Supplementary" else "Primary", trailing = {
                        if (permissions.update) TextButton({ act { repo.api.setEbookStatus(item.id, f.ino) } }) { Text(if (f.isSupplementary == true) "Set primary" else "Set supplementary") }
                    }) { nav.go("reader/${item.id}?file=${f.ino}") }
                }
            }
        }

        androidx.activity.compose.BackHandler(fullCover) { fullCover = false }
        // Grows out of the cover near the top of the page and shrinks back into it.
        val origin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0.3f)
        androidx.compose.animation.AnimatedVisibility(fullCover,
            enter = fadeIn(Motion.quick()) + scaleIn(Motion.sheet(), 0.6f, origin), exit = fadeOut(Motion.quick()) + scaleOut(Motion.sheet(), 0.6f, origin)) {
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xF2000000)).combined({ fullCover = false })) {
                ArtCover(coverUrl(item.id), title, Modifier.fillMaxSize().padding(16.dp))
            }
        }

        if (menu) AlertDialog({ menu = false }, confirmButton = { TextButton({ menu = false }) { Text(tr("ButtonClose", "Close")) } }, text = {
            LazyColumn {
                fun entry(label: String, onClick: () -> Unit) = item { Row2(L(label)) { menu = false; onClick() } }
                if (episodeId == null) entry("Edit, share, files and more…") { nav.go("manage/${item.id}") }
                entry("History") { nav.go("history/${nav.enc(key)}") }
                entry(if (mine?.isFinished == true) "Mark as not finished" else "Mark as finished") { act { repo.setFinished(item.id, episodeId, mine?.isFinished != true) } }
                if (mine != null) entry("Discard progress") { dialog = "discard" }
                entry("Add to playlist") { dialog = "playlist" }
                if (item.hasEbook && episodeId == null) entry("Send ebook to device") { dialog = "send" }
                if (permissions.update) entry("RSS feed") { dialog = "rss" }
                if (local != null) entry("Manage local files") { nav.go("local/${nav.enc(repo.scope)}/${nav.enc(key)}") }
                if (item.mediaType == "podcast" && (permissions.upload || permissions.download) && !meta.feedUrl.isNullOrEmpty()) entry("Find episodes") { nav.go("feed/${item.id}") }
                if (local == null && canPlay) entry("Download to a folder…") { prefs.edit().putBoolean("use-folder", true).apply(); pendingDownload = item to episodeId; folderPicker.launch(null) }
                entry("Go to web client") { openInBrowser(context, "${repo.api.base}/item/${item.id}") }
                entry("More info") { dialog = "info" }
            }
        })
        when (dialog) {
            "discard" -> Confirm("Discard progress", title, "Discard", { dialog = null }) { act { repo.discardProgress(item.id, episodeId) } }
            "playlist" -> PlaylistPicker(item, episodeId) { dialog = null }
            "send" -> {
                val devices by load(Unit) { org.abs.app.data.Loaded(ereaderDevices(repo), false) }
                AlertDialog({ dialog = null }, confirmButton = { TextButton({ dialog = null }) { Text(tr("ButtonCancel", "Cancel")) } }, text = {
                    Box(Modifier.height(240.dp)) { Content(devices) { list ->
                        if (list.isEmpty()) Empty("No e-reader devices are set up on the server")
                        else LazyColumn { items(list) { name -> Row2(name) { dialog = null; act { repo.api.sendEbook(item.id, name); message.value = "Sent to $name" } } } }
                    } }
                })
            }
            "rss" -> RssDialog(item) { dialog = null }
            "info" -> AlertDialog({ dialog = null }, confirmButton = { TextButton({ dialog = null }) { Text(tr("ButtonClose", "Close")) } }, text = {
                Text(listOfNotNull("ID: ${item.id}", episodeId?.let { "Episode: $it" }, "Added: ${formatDate(item.addedAt)}", "Updated: ${formatDate(item.updatedAt)}",
                    meta.publisher?.let { "Publisher: $it" }, meta.language?.let { "Language: $it" }, "Tracks: ${item.media.tracks.size}", "Files: ${item.libraryFiles.size}").joinToString("\n"))
            })
        }
    }
}

internal fun <T> androidx.compose.foundation.lazy.LazyListScope.section(
    key: String, title: String, rows: List<T>, open: MutableState<Boolean>, name: (T) -> String, detail: (T) -> String, onClick: (T) -> Unit,
) {
    // Folded away until asked for, as in the original.
    item {
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).combined({ open.value = !open.value })) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${tr(key, title)} (${rows.size})", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Icon(if (open.value) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, if (open.value) "Collapse" else "Expand")
            }
        }
    }
    if (open.value) items(rows) { Box(Modifier.animateItem()) { Row2(name(it), detail(it)) { onClick(it) } } }
}

enum class EpisodeFilter { ALL, UNPLAYED, IN_PROGRESS, FINISHED }
enum class EpisodeSort { NEWEST, OLDEST, TITLE, DURATION }

fun filterEpisodes(episodes: List<Episode>, progress: (Episode) -> MediaProgress?, filter: EpisodeFilter, sort: EpisodeSort): List<Episode> {
    val kept = episodes.filter {
        val p = progress(it)
        when (filter) {
            EpisodeFilter.ALL -> true
            EpisodeFilter.UNPLAYED -> p == null || p.progress == 0.0 && !p.isFinished
            EpisodeFilter.IN_PROGRESS -> p != null && !p.isFinished && p.progress > 0
            EpisodeFilter.FINISHED -> p?.isFinished == true
        }
    }
    return when (sort) {
        EpisodeSort.NEWEST -> kept.sortedByDescending { it.publishedAt ?: 0 }
        EpisodeSort.OLDEST -> kept.sortedBy { it.publishedAt ?: 0 }
        EpisodeSort.TITLE -> kept.sortedBy { it.title.lowercase() }
        EpisodeSort.DURATION -> kept.sortedByDescending { it.duration }
    }
}

private val episodeFilter = mutableStateOf(EpisodeFilter.ALL)
private val episodeSort = mutableStateOf(EpisodeSort.NEWEST)

private fun androidx.compose.foundation.lazy.LazyListScope.episodes(item: LibraryItem, nav: Nav, progress: Map<String, MediaProgress>, onPlay: (String) -> Unit) {
    val list = filterEpisodes(item.media.episodes, { progress[progressKey(item.id, it.id)] }, episodeFilter.value, episodeSort.value)
    item {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text("Episodes (${list.size})", style = MaterialTheme.typography.titleMedium)
            Row { EpisodeFilter.entries.forEach { f -> FilterChip(episodeFilter.value == f, { episodeFilter.value = f }, { Text(f.name.lowercase().replace('_', ' ')) }, Modifier.padding(end = 4.dp)) } }
            Row { EpisodeSort.entries.forEach { s -> FilterChip(episodeSort.value == s, { episodeSort.value = s }, { Text(s.name.lowercase()) }, Modifier.padding(end = 4.dp)) } }
        }
    }
    items(list, key = { it.id }) { e ->
        val p = progress[progressKey(item.id, e.id)]
        Row2(e.title, listOfNotNull(e.publishedAt?.let(::formatDate), formatClock((e.duration * 1000).toLong()), p?.let { if (it.isFinished) "✓" else "${(it.progress * 100).toInt()}%" }).joinToString(" · "),
            trailing = { IconButton({ onPlay(e.id) }) { Icon(Icons.Filled.PlayArrow, "Play ${e.title}") } }) { nav.go("episode/${item.id}/${e.id}") }
    }
}

@Composable
fun PlaylistPicker(item: LibraryItem, episodeId: String?, onDismiss: () -> Unit) {
    val graph = LocalContext.current.graph
    val repo = graph.session()?.repo ?: return
    val scope = graph.scope
    val lists by load(item.libraryId) { repo.playlists(item.libraryId) }
    var name by remember { mutableStateOf("") }
    fun run(block: suspend () -> Unit) {
        onDismiss()
        scope.launch { try { block(); refreshSignal.value++ } catch (e: Exception) { message.value = e.message } }
    }
    AlertDialog(onDismiss, confirmButton = { TextButton(onDismiss) { Text(tr("ButtonClose", "Close")) } }, title = { Text(L("Add to playlist")) }, text = {
        Column(Modifier.height(360.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text(L("New playlist")) }, singleLine = true, trailingIcon = {
                IconButton({ run { repo.api.createPlaylist(item.libraryId, name.trim(), item.id, episodeId) } }, enabled = name.isNotBlank()) { Icon(Icons.Filled.Add, L("Create")) }
            })
            Content(lists) { all ->
                LazyColumn { items(all) { p ->
                    val has = p.items.any { it.libraryItemId == item.id && it.episodeId == episodeId }
                    Row2(p.name, if (has) "✓ tap to remove" else null) {
                        run { if (has) repo.api.removeFromPlaylist(p.id, item.id, episodeId) else repo.api.addToPlaylist(p.id, item.id, episodeId) }
                    }
                } }
            }
        }
    })
}

private suspend fun ereaderDevices(repo: org.abs.app.data.Repository): List<String> {
    // The device list is part of the authorize response.
    val body = org.abs.network.AbsJson.parseToJsonElement(repo.api.postRaw("/api/authorize"))
    val devices = (body as kotlinx.serialization.json.JsonObject)["ereaderDevices"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
    return devices.mapNotNull { ((it as? kotlinx.serialization.json.JsonObject)?.get("name") as? kotlinx.serialization.json.JsonPrimitive)?.content }
}


@Composable
private fun RssDialog(item: LibraryItem, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val graph = context.graph
    val repo = graph.session()?.repo ?: return
    val feed by load(item.id) {
        val raw = org.abs.network.AbsJson.parseToJsonElement(repo.api.getRaw("/api/items/${item.id}?expanded=1&include=rssfeed")) as kotlinx.serialization.json.JsonObject
        val f = raw["rssFeed"] as? kotlinx.serialization.json.JsonObject
        org.abs.app.data.Loaded(f?.let { (it["id"] as kotlinx.serialization.json.JsonPrimitive).content to (it["feedUrl"] as kotlinx.serialization.json.JsonPrimitive).content }, false)
    }
    var slug by remember { mutableStateOf(slugify(item.title).ifEmpty { item.id }) }
    var owner by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var hide by remember { mutableStateOf(true) }
    fun run(block: suspend () -> Unit) { onDismiss(); graph.scope.launch { try { block() } catch (e: Exception) { message.value = e.message } } }
    val open = (feed as? LoadState.Ready)?.value
    AlertDialog(onDismiss, title = { Text(L("RSS feed")) },
        confirmButton = {
            if (feed is LoadState.Ready) TextButton({
                if (open != null) run { repo.api.closeFeed(open.first) }
                else run { repo.api.openFeed(item.id, RssFeedRequest(repo.api.base, slug, RssDetails(owner.ifBlank { null }, email.ifBlank { null }, hide))) }
            }) { Text(if (open != null) "Close feed" else "Open feed") }
        },
        dismissButton = { TextButton(onDismiss) { Text(tr("ButtonCancel", "Cancel")) } },
        text = {
            if (open != null) Column {
                val url = repo.api.absolute(open.second)
                Text(url)
                val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                TextButton({ clipboard.setPrimaryClip(android.content.ClipData.newPlainText("RSS feed", url)) }) { Text(L("Copy URL")) }
                TextButton({ openInBrowser(context, url) }) { Text(L("View")) }
            } else Column {
                OutlinedTextField(slug, { slug = slugify(it).let { s -> if (it.endsWith("-") && s.isNotEmpty()) "$s-" else s } }, label = { Text(L("Slug")) })
                OutlinedTextField(owner, { owner = it }, label = { Text(L("Owner name")) })
                OutlinedTextField(email, { email = it }, label = { Text(L("Owner email")) })
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(hide, { hide = it }); Text(L("Prevent indexing")) }
            }
        })
}

/** Series with ids, which expanded items send as a list and collapsed ones as a single object. */
private fun seriesRefs(meta: Metadata): List<NamedRef> = runCatching {
    when (val raw = meta.series) {
        is kotlinx.serialization.json.JsonArray -> raw.map { org.abs.network.AbsJson.decodeFromJsonElement(NamedRef.serializer(), it) }
        is kotlinx.serialization.json.JsonObject -> listOf(org.abs.network.AbsJson.decodeFromJsonElement(NamedRef.serializer(), raw))
        else -> emptyList()
    }
}.getOrDefault(emptyList()).filter { it.id.isNotEmpty() }
