package org.abs.app.ui.web

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*
import org.abs.app.graph
import org.abs.app.ui.*
import org.abs.model.*

/** Everything the web client offers for one item, gathered on one screen. */
@Composable
fun ManageItem(id: String, nav: Nav) {
    val api = api() ?: return
    val context = LocalContext.current
    val graph = context.graph
    val access = access()
    val task = rememberTask()
    var hard by remember { mutableStateOf(false) }
    var lists by remember { mutableStateOf(false) }
    val zip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            message.value = L("Downloading ZIP…")
            task("ZIP saved") { context.contentResolver.openOutputStream(uri)!!.use { api.download("/api/items/$id/download", it) } }
        }
    }
    Page("More actions", nav) {
        Remote("/api/items/$id?expanded=1&include=share") { item ->
            val title = item.text("media.metadata.title")
            val podcast = item.text("mediaType") == "podcast"
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(api.coverUrl(id), title, Modifier.size(88.dp))
                    Column {
                        Text(title, style = MaterialTheme.typography.titleLarge)
                        Text(item.text("media.metadata.authorName").ifEmpty { item.text("media.metadata.author") }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Tiles(buildList {
                    if (!podcast) {
                        add(Triple(Icons.Filled.SkipNext, "Play next") { graph.player.enqueue(QueueEntry(id, null, title), next = true); message.value = L("Will play next") })
                        add(Triple(Icons.Filled.AddToQueue, "Add to queue") { graph.player.enqueue(QueueEntry(id, null, title)); message.value = L("Added to queue") })
                    }
                    if (access.update) add(Triple(Icons.Filled.PlaylistAdd, "Add to list") { lists = true })
                    add(Triple(Icons.Filled.FolderOpen, "Files") { nav.go("files/$id") })
                    if (access.download) add(Triple(Icons.Filled.FolderZip, "Download as ZIP") { zip.launch("${slugify(title).ifEmpty { "item" }}.zip") })
                    add(Triple(Icons.Filled.History, "Listening sessions") { nav.go("item-sessions/$id") })
                    if (podcast) add(Triple(Icons.Filled.Podcasts, "Episodes") { nav.go("episodes/$id") })
                    if (podcast && access.update) add(Triple(Icons.Filled.Schedule, "Auto-download schedule") { nav.go("schedule/$id") })
                })
                if (access.update) {
                    Header("Edit")
                    Tiles(buildList {
                        add(Triple(Icons.Filled.Edit, "Details") { nav.go("edit/$id") })
                        add(Triple(Icons.Filled.Image, "Cover") { nav.go("cover/$id") })
                        add(Triple(Icons.Filled.ManageSearch, "Match") { nav.go("match/$id") })
                        if (!podcast) add(Triple(Icons.Filled.Toc, "Chapters") { nav.go("chapters/$id") })
                        if (!podcast && access.admin) add(Triple(Icons.Filled.Build, "Tools") { nav.go("tools/$id") })
                        add(Triple(Icons.Filled.Sync, "Rescan item") { task("Rescan finished") { api.call("POST", "/api/items/$id/scan") } })
                    })
                    item.objects("media.metadata.authors").forEach { a -> Line("Edit author: ${a.text("name")}", icon = Icons.Filled.Person) { nav.go("author-edit/${a.text("id")}") } }
                    item.objects("media.metadata.series").forEach { s -> Line("Edit series: ${s.text("name")}", icon = Icons.Filled.CollectionsBookmark) { nav.go("series-edit/${s.text("id")}") } }
                }
                if (access.admin) {
                    // A share points at the book itself; podcast episodes are shared from here one at a time.
                    Header("Share link")
                    ShareSection(item)
                }
                if (access.delete) {
                    Header("Delete")
                    Toggle("Also delete files from the server's disk", hard) { hard = it }
                    Danger("Delete item", if (hard) "“$title” and its files are permanently deleted." else "“$title” is removed from the library database.") {
                        task("Item deleted") { api.call("DELETE", "/api/items/$id?hard=${if (hard) 1 else 0}"); nav.back(); nav.back() }
                    }
                }
            }
        }
    }
    if (lists) AddToList(listOf(id)) { lists = false }
}

@Composable
private fun ShareSection(item: JsonElement) {
    val api = api() ?: return
    val context = LocalContext.current
    val task = rememberTask()
    val share = item.at("mediaItemShare") as? JsonObject
    val podcast = item.text("mediaType") == "podcast"
    var episode by remember { mutableStateOf("") }
    if (share != null) {
        val url = "${api.base}/share/${share.text("slug")}"
        Note(url)
        Buttons {
            Button({
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), "Share link"))
            }) { Text(L("Send link")) }
            Danger("Remove share") { task("Share removed") { api.call("DELETE", "/api/share/mediaitem/${share.text("id")}") } }
        }
        return
    }
    var slug by remember { mutableStateOf(slugify(item.text("media.metadata.title"))) }
    var days by remember { mutableStateOf("7") }
    var downloadable by remember { mutableStateOf(false) }
    if (podcast) Choice("Episode", episode, item.objects("media.episodes").map { it.text("id") to it.text("title") }) { episode = it }
    Input("Link name", slug, { slug = slugify(it).ifEmpty { it } })
    Input("Expires in days (0 = never)", days, { days = it.filter(Char::isDigit).take(4) }, number = true)
    Toggle("Allow download", downloadable) { downloadable = it }
    Button({
        task("Share created") {
            val d = days.toLongOrNull() ?: 0
            api.call("POST", "/api/share/mediaitem", obj("slug" to slug, "expiresAt" to if (d == 0L) 0 else System.currentTimeMillis() + d * 86_400_000,
                "mediaItemType" to if (podcast) "podcastEpisode" else "book", "mediaItemId" to if (podcast) episode else item.text("media.id"), "isDownloadable" to downloadable))
        }
    }, enabled = slug.isNotBlank() && (!podcast || episode.isNotEmpty())) { Text(L("Create link")) }
}

/** Adds books to a new or existing collection or playlist. */
@Composable
fun AddToList(ids: List<String>, onDismiss: () -> Unit) {
    val api = api() ?: return
    val task = rememberTask()
    val access = access()
    var creating by remember { mutableStateOf<String?>(null) }
    Sheet("Add ${ids.size} to…", onDismiss) {
        Remote("/api/items/${ids.first()}") { first ->
            val library = first.text("libraryId")
            Column(Modifier.heightIn(max = 460.dp)) {
                androidx.compose.foundation.lazy.LazyColumn {
                    item {
                        Header("Collections")
                        if (access.update) Line("New collection") { creating = "collections:$library" }
                        Remote("/api/libraries/$library/collections") { data ->
                            Column {
                                data.objects("results").forEach { c ->
                                    Line(c.text("name")) { task("Added") { api.call("POST", "/api/collections/${c.text("id")}/batch/add", obj("books" to ids)); onDismiss() } }
                                }
                            }
                        }
                        Header("Playlists")
                        Line("New playlist") { creating = "playlists:$library" }
                        Remote("/api/libraries/$library/playlists") { data ->
                            Column {
                                data.objects("results").forEach { p ->
                                    Line(p.text("name")) { task("Added") { api.call("POST", "/api/playlists/${p.text("id")}/batch/add", obj("items" to ids.map { obj("libraryItemId" to it) })); onDismiss() } }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    creating?.let { target ->
        val (kind, library) = target.split(':')
        TextPrompt(if (kind == "collections") "New collection" else "New playlist", "", { creating = null }) { name ->
            task("Created") {
                api.call("POST", "/api/$kind", if (kind == "collections") obj("libraryId" to library, "name" to name, "books" to ids)
                else obj("libraryId" to library, "name" to name, "items" to ids.map { obj("libraryItemId" to it) }))
                onDismiss()
            }
        }
    }
}

@Composable
fun EditList(id: String, playlist: Boolean, nav: Nav) {
    val api = api() ?: return
    val access = access()
    val task = rememberTask()
    val kind = if (playlist) "playlists" else "collections"
    Page(if (playlist) "Edit playlist" else "Edit collection", nav) {
        if (!playlist && !access.update) { Note("You do not have permission to edit collections."); return@Page }
        Remote("/api/$kind/$id") { data ->
            val entries = data.objects(if (playlist) "items" else "books")
            var order by remember(data) { mutableStateOf(entries) }
            val initial = obj("name" to data.text("name"), "description" to data.text("description"))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SaveForm(initial, listOf(Field("name", "Name"), Field("description", "Description", Kind.LONG))) { changed, _ -> api.call("PATCH", "/api/$kind/$id", changed) }
                Header("Order")
                order.forEachIndexed { i, e ->
                    val title = e.text("episode.title").ifEmpty { e.text("libraryItem.media.metadata.title") }.ifEmpty { e.text("media.metadata.title") }
                    Line("${i + 1}. $title", menu = listOf(
                        "Move up" to { order = order.moved(i, -1) }, "Move down" to { order = order.moved(i, 1) },
                        "Remove" to {
                            task("Removed") {
                                if (playlist) api.call("DELETE", "/api/playlists/$id/item/${e.text("libraryItemId")}" + e.text("episodeId").let { if (it.isEmpty()) "" else "/$it" })
                                else api.call("DELETE", "/api/collections/$id/book/${e.text("id")}")
                            }
                            Unit
                        },
                    ))
                }
                Button({
                    task("Order saved") {
                        val body = if (playlist) obj("items" to order.map { e ->
                            val episode = e.text("episodeId")
                            if (episode.isEmpty()) obj("libraryItemId" to e.text("libraryItemId")) else obj("libraryItemId" to e.text("libraryItemId"), "episodeId" to episode)
                        }) else obj("books" to order.map { it.text("id") })
                        api.call("PATCH", "/api/$kind/$id", body)
                    }
                }, enabled = order != entries) { Text(L("Save order")) }
                Buttons {
                    if (!playlist) OutlinedButton({ task("Playlist created") { api.call("POST", "/api/playlists/collection/$id") } }) { Text(L("Make a playlist")) }
                    if (playlist || access.delete) Danger("Delete") { task("Deleted") { api.call("DELETE", "/api/$kind/$id"); nav.back(); nav.back() } }
                }
            }
        }
    }
}

@Composable
fun ItemSessions(id: String, nav: Nav) = Page("Listening sessions", nav) {
    Remote("/api/me/item/listening-sessions/$id?itemsPerPage=50") { data ->
        val sessions = data.objects("sessions")
        Column { if (sessions.isEmpty()) Note("No sessions yet"); sessions.forEach { SessionLine(it) } }
    }
    OutlinedButton({ nav.go("history/$id") }) { Text(L("History on this device")) }
}

@Composable
fun AccountExtras(nav: Nav) {
    val api = api() ?: return
    val access = access()
    val task = rememberTask()
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    Page("Account security", nav) {
        Header("Change password")
        Input("Current password", old, { old = it }, secret = true)
        Input("New password", new, { new = it }, secret = true)
        Input("New password again", again, { again = it }, secret = true)
        if (again.isNotEmpty() && again != new) Note("The passwords do not match")
        Button({ task("Password changed") { api.call("PATCH", "/api/me/password", obj("password" to old, "newPassword" to new)); old = ""; new = ""; again = "" } },
            enabled = new.isNotEmpty() && new == again) { Text(L("Change password")) }

        if (access.ereader) {
            Header("My e-reader devices")
            val revision by refreshSignal.collectAsState()
            var state by remember { mutableStateOf<Pair<String, List<JsonObject>>?>(null) }
            LaunchedEffect(revision) {
                runCatching { api.call("POST", "/api/authorize") }.onSuccess { a ->
                    val me = a.text("user.id")
                    state = me to a.objects("ereaderDevices").filter { it.strings("users") == listOf(me) }
                }
            }
            state?.let { (me, devices) -> DeviceList(devices, null, me) { api.call("POST", "/api/me/ereader-devices", obj("ereaderDevices" to it)) } }
        }

        Header("Signed-in devices")
        Remote("/api/me/sessions?itemsPerPage=50") { data ->
            val sessions = data.objects("sessions")
            Column {
                sessions.forEach { s ->
                    Line(s.text("deviceInfo.deviceName").ifEmpty { s.text("userAgent") }.ifEmpty { "Unknown device" } + if (s.bool("current")) " (this one)" else "",
                        "${s.text("ipAddress")} · last used ${formatDate(s.long("updatedAt"))}",
                        if (s.bool("current")) emptyList() else listOf("Log out" to { task("Logged out") { api.call("DELETE", "/api/me/sessions/${s.text("id")}") }; Unit }))
                }
                if (sessions.any { !it.bool("current") }) Danger("Log out all other devices", "Every other device has to sign in again.") {
                    task("Other devices logged out") {
                        // Logged out one at a time so this device stays signed in.
                        sessions.filterNot { it.bool("current") }.forEach { api.call("DELETE", "/api/me/sessions/${it.text("id")}") }
                    }
                }
            }
        }
    }
}

@Composable
fun LibraryStats(library: Library, nav: Nav) = Page("${library.name} statistics", nav) {
    Remote("/api/libraries/${library.id}/stats") { data ->
        Column {
            Line("${data.long("totalItems")} items", "${formatSize(data.long("totalSize"))} · ${formatClock(data.long("totalDuration") * 1000)} · ${data.long("numAudioTracks")} tracks")
            Line("${data.long("totalAuthors")} authors", "${data.long("totalGenres")} genres")
            Header("Top authors")
            data.objects("authorsWithCount").take(10).forEach { a -> Line(a.text("name"), "${a.long("count")} ${if (a.long("count") == 1L) "book" else "books"}") { nav.go("author/${a.text("id")}") } }
            Header("Top genres")
            data.objects("genresWithCount").take(10).forEach { Line(it.text("genre"), "${it.long("count")} ${if (it.long("count") == 1L) "item" else "items"}") }
            Header("Largest")
            data.objects("largestItems").take(10).forEach { Line(it.text("title"), formatSize(it.long("size"))) { nav.go("item/${it.text("id")}") } }
            Header("Longest")
            data.objects("longestItems").take(10).forEach { Line(it.text("title"), formatClock(it.long("duration") * 1000)) { nav.go("item/${it.text("id")}") } }
        }
    }
}

@Composable
fun Narrators(library: Library, nav: Nav) {
    val api = api() ?: return
    val access = access()
    val task = rememberTask()
    var renaming by remember { mutableStateOf<JsonObject?>(null) }
    Page("Narrators", nav) {
        Remote("/api/libraries/${library.id}/narrators") { data ->
            val narrators = data.objects("narrators")
            Column {
                if (narrators.isEmpty()) Note("No narrators")
                narrators.forEach { n ->
                    val name = n.text("name")
                    Line(name, "${n.long("numBooks")} ${if (n.long("numBooks") == 1L) "book" else "books"}", if (!access.update) emptyList() else listOf(
                        "Rename" to { renaming = n },
                        "Remove from all books" to { task("Removed") { api.call("DELETE", "/api/libraries/${library.id}/narrators/${api.query(n.text("id"))}") }; Unit },
                    )) { nav.go("filtered/${nav.enc(encodeFilter("narrators", name))}/${nav.enc(name)}") }
                }
            }
        }
    }
    renaming?.let { n ->
        TextPrompt("Rename narrator", n.text("name"), { renaming = null }) { name ->
            task("Renamed") { api.call("PATCH", "/api/libraries/${library.id}/narrators/${api.query(n.text("id"))}", obj("name" to name)) }
        }
    }
}

@Composable
fun PodcastTools(library: Library, nav: Nav) {
    val api = api() ?: return
    val context = LocalContext.current
    val access = access()
    val task = rememberTask()
    var feeds by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    var folder by remember { mutableStateOf("") }
    var auto by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-opml")) { uri ->
        if (uri != null) task("OPML saved") { context.contentResolver.openOutputStream(uri)!!.use { api.download("/api/libraries/${library.id}/opml", it) } }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) task {
            val text = context.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            feeds = api.call("POST", "/api/podcasts/opml/parse", obj("opmlText" to text)).objects("feeds").map { it.text("title") to it.text("feedUrl") }
            chosen = feeds.map { it.second }.toSet()
        }
    }
    Page("Podcast tools", nav) {
        Header("Server download queue")
        Remote("/api/libraries/${library.id}/episode-downloads") { data ->
            val current = data.at("currentDownload")
            val queue = data.objects("queue")
            Column {
                if (current == null && queue.isEmpty()) Note("Nothing queued")
                current?.let { Line(it.text("episodeDisplayTitle"), "Downloading · ${it.text("podcastTitle")}") }
                queue.forEach { Line(it.text("episodeDisplayTitle"), it.text("podcastTitle")) }
                Buttons {
                    TextButton({ refreshSignal.value++ }) { Text(L("Refresh")) }
                    queue.map { it.text("libraryItemId") }.distinct().takeIf { it.isNotEmpty() }?.let { items ->
                        TextButton({ task("Queue cleared") { items.forEach { api.call("GET", "/api/podcasts/$it/clear-queue") } } }) { Text(L("Clear queue")) }
                    }
                }
            }
        }
        Header("OPML")
        Buttons {
            Button({ export.launch("${slugify(library.name)}.opml") }) { Text(L("Export")) }
            if (access.admin) OutlinedButton({ import.launch(arrayOf("*/*")) }) { Text(L("Import")) }
        }
        if (feeds.isNotEmpty()) {
            feeds.forEach { (title, url) -> Toggle(title.ifEmpty { url }, url in chosen) { chosen = if (it) chosen + url else chosen - url } }
            Remote("/api/libraries/${library.id}") { data ->
                val folders = data.objects("folders").map { it.text("id") to it.text("fullPath") }
                LaunchedEffect(folders) { if (folder.isEmpty()) folder = folders.firstOrNull()?.first.orEmpty() }
                Choice("Folder", folder, folders) { folder = it }
            }
            Toggle("Auto-download new episodes", auto) { auto = it }
            Button({
                task("Adding podcasts on the server") {
                    api.call("POST", "/api/podcasts/opml/create", obj("feeds" to chosen.toList(), "libraryId" to library.id, "folderId" to folder, "autoDownloadEpisodes" to auto))
                    feeds = emptyList()
                }
            }, enabled = chosen.isNotEmpty() && folder.isNotEmpty()) { Text("Add ${chosen.size} podcasts") }
        }
    }
}

@Composable
fun QueueList() {
    val player = LocalContext.current.graph.player
    val queue by player.queue.collectAsState()
    Column(Modifier.heightIn(max = 420.dp)) {
        if (queue.isEmpty()) Text(L("The queue is empty. Add books from their “More” menu."))
        androidx.compose.foundation.lazy.LazyColumn {
            items(queue.size) { i ->
                val e = queue[i]
                Line(e.title, menu = listOf(
                    "Move up" to { player.setQueue(Queue.move(queue, i, i - 1)) }, "Move down" to { player.setQueue(Queue.move(queue, i, i + 1)) },
                    "Remove" to { player.setQueue(Queue.remove(queue, e)) },
                )) { player.playFromQueue(e) }
            }
        }
        if (queue.isNotEmpty()) TextButton({ player.setQueue(emptyList()) }) { Text(L("Clear queue")) }
    }
}

const val CHANGELOG = "• Play queue and auto-play of the next book or episode\n• Edit, match, chapters, covers, files and upload\n" +
    "• Server administration\n• Collections and playlists editing, multi-select\n• Share links, ZIP download, narrators, library statistics"

/** Shown once after an update. */
@Composable
fun WhatsNew() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("whats-new", 0) }
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    var show by remember { mutableStateOf(prefs.getString("seen", null).let { it != null && it != version }) }
    LaunchedEffect(Unit) { if (prefs.getString("seen", null) == null) prefs.edit().putString("seen", version).apply() }
    if (show) {
        fun close() { prefs.edit().putString("seen", version).apply(); show = false }
        AlertDialog(::close, title = { Text("What's new in $version") }, text = { Text(CHANGELOG) }, confirmButton = { TextButton(::close) { Text("OK") } })
    }
}
