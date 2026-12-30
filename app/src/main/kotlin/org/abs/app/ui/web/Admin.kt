package org.abs.app.ui.web

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*
import org.abs.app.ui.*
import org.abs.model.*

val ADMIN_PAGES = listOf(
    "settings" to "Settings", "libraries" to "Libraries", "users" to "Users", "sessions" to "Listening sessions", "backups" to "Backups",
    "log" to "Server log", "notifications" to "Notifications", "email" to "Email & e-readers", "feeds" to "RSS feeds", "apikeys" to "API keys",
    "auth" to "Authentication", "metadata" to "Tags, genres & providers", "stats" to "Server statistics", "tasks" to "Tasks",
)

private val ADMIN_ICONS = mapOf(
    "settings" to Icons.Filled.Settings, "libraries" to Icons.Filled.LibraryBooks, "users" to Icons.Filled.People, "sessions" to Icons.Filled.History,
    "backups" to Icons.Filled.Backup, "log" to Icons.Filled.Terminal, "notifications" to Icons.Filled.Notifications, "email" to Icons.Filled.Email,
    "feeds" to Icons.Filled.RssFeed, "apikeys" to Icons.Filled.Key, "auth" to Icons.Filled.Lock, "metadata" to Icons.Filled.Sell,
    "stats" to Icons.Filled.BarChart, "tasks" to Icons.Filled.Checklist,
)

@Composable
fun AdminHome(nav: Nav) = Page("Server administration", nav) {
    if (!access().admin) Note("Only an administrator can use these screens.")
    else Tiles(ADMIN_PAGES.map { (key, title) -> Triple(ADMIN_ICONS.getValue(key), title) { nav.go("admin/$key") } })
}

@Composable
fun AdminPage(page: String, nav: Nav) {
    if (!access().admin) return
    val title = ADMIN_PAGES.firstOrNull { it.first == page }?.second ?: page
    Page(title, nav) {
        when (page) {
            "settings" -> ServerSettingsPage()
            "libraries" -> LibrariesPage(nav)
            "users" -> UsersPage(nav)
            "sessions" -> SessionsPage()
            "backups" -> BackupsPage()
            "log" -> LogPage()
            "notifications" -> NotificationsPage()
            "email" -> EmailPage()
            "feeds" -> FeedsPage()
            "apikeys" -> ApiKeysPage()
            "auth" -> AuthPage()
            "metadata" -> MetadataPage()
            "stats" -> ServerStatsPage()
            "tasks" -> TaskList()
        }
    }
}

private val DATE_FORMATS = listOf("MM/dd/yyyy", "dd/MM/yyyy", "dd.MM.yyyy", "yyyy-MM-dd", "MMM do, yyyy", "dd MMM yyyy").map { it to it }

@Composable
private fun ServerSettingsPage() {
    val api = api() ?: return
    val task = rememberTask()
    var settings by remember { mutableStateOf<JsonObject?>(null) }
    val revision by refreshSignal.collectAsState()
    LaunchedEffect(revision) { runCatching { api.call("POST", "/api/authorize").at("serverSettings") as JsonObject }.onSuccess { settings = it }.onFailure { message.value = it.message } }
    val s = settings ?: return LinearProgressIndicator(Modifier.fillMaxWidth())
    SaveForm(s, listOf(
        Field("storeCoverWithItem", "Store covers with items", Kind.BOOL), Field("storeMetadataWithItem", "Store metadata with items", Kind.BOOL),
        Field("sortingIgnorePrefix", "Ignore prefixes when sorting", Kind.BOOL), Field("chromecastEnabled", "Chromecast support", Kind.BOOL),
        Field("dateFormat", "Date format", Kind.CHOICE, DATE_FORMATS), Field("timeFormat", "Time format", Kind.CHOICE, listOf("HH:mm" to "24 hour", "h:mma" to "12 hour")),
        Field("language", "Default server language"), Field("allowIframe", "Allow embedding in an iframe", Kind.BOOL),
        Field("allowedOrigins", "CORS allowed origins (comma separated)", Kind.LIST),
        Field("scannerParseSubtitle", "Scanner: parse subtitles", Kind.BOOL), Field("scannerFindCovers", "Scanner: find covers", Kind.BOOL),
        Field("scannerCoverProvider", "Cover provider"), Field("scannerPreferMatchedMetadata", "Prefer matched metadata", Kind.BOOL),
        Field("scannerDisableWatcher", "Disable folder watcher", Kind.BOOL),
        Field("homeBookshelfView", "Home view", Kind.CHOICE, listOf("0" to "Skeuomorphic", "1" to "Standard")),
        Field("bookshelfView", "Library view", Kind.CHOICE, listOf("0" to "Skeuomorphic", "1" to "Standard")),
    )) { changed, _ ->
        // The two view settings are numbers on the server.
        val body = JsonObject(changed.mapValues { (k, v) -> if (k.endsWith("ookshelfView")) JsonPrimitive((v as JsonPrimitive).content.toInt()) else v })
        api.call("PATCH", "/api/settings", body)
    }
    var prefixes by remember(s) { mutableStateOf(s.strings("sortingPrefixes").joinToString(", ")) }
    Input("Sorting prefixes", prefixes, { prefixes = it })
    Button({ task("Prefixes saved") { api.call("PATCH", "/api/sorting-prefixes", obj("sortingPrefixes" to splitList(prefixes))) } }) { Text(L("Save prefixes")) }
    Header("Cache")
    Buttons {
        Danger("Purge all cache") { task("Cache purged") { api.call("POST", "/api/cache/purge") } }
        Danger("Purge items cache") { task("Items cache purged") { api.call("POST", "/api/cache/items/purge") } }
    }
}

// ---- libraries

private val PRECEDENCE = listOf("folderStructure", "audioMetatags", "nfoFile", "txtFiles", "opfFile", "absMetadata")

private fun libraryFields(mediaType: String) = buildList {
    add(Field("name", "Name"))
    add(Field("icon", "Icon", Kind.CHOICE, listOf("database", "audiobookshelf", "books-1", "books-2", "book-1", "microphone-1", "microphone-3", "radio", "podcast", "rss", "headphones", "music").map { it to it }))
    add(Field("provider", "Metadata provider"))
    if (mediaType == "podcast") add(Field("settings.podcastSearchRegion", "Podcast search region"))
    add(Field("settings.coverAspectRatio", "Cover shape", Kind.CHOICE, listOf("1" to "Square", "0" to "Tall (1.6)")))
    if (mediaType == "book") {
        add(Field("settings.audiobooksOnly", "Audiobooks only", Kind.BOOL))
        add(Field("settings.skipMatchingMediaWithAsin", "Skip matching books with ASIN", Kind.BOOL))
        add(Field("settings.skipMatchingMediaWithIsbn", "Skip matching books with ISBN", Kind.BOOL))
        add(Field("settings.hideSingleBookSeries", "Hide single-book series", Kind.BOOL))
        add(Field("settings.onlyShowLaterBooksInContinueSeries", "Only later books in Continue Series", Kind.BOOL))
        add(Field("settings.epubsAllowScriptedContent", "Allow scripted content in EPUBs", Kind.BOOL))
        add(Field("settings.metadataPrecedence", "Metadata precedence, lowest first", Kind.LIST))
    }
    add(Field("settings.markAsFinishedTimeRemaining", "Finished when seconds left", Kind.NUMBER))
    add(Field("settings.markAsFinishedPercentComplete", "…or when percent complete", Kind.NUMBER))
    add(Field("settings.disableWatcher", "Disable folder watcher", Kind.BOOL))
    add(Field("settings.autoScanCronExpression", "Scan schedule", Kind.CRON))
}

/** Settings the server stores as numbers or null, but which the form holds as text. */
private fun typedLibrary(o: JsonObject): JsonObject {
    val settings = o["settings"] as? JsonObject ?: return o
    val fixed = settings.toMutableMap()
    settings["coverAspectRatio"]?.let { fixed["coverAspectRatio"] = JsonPrimitive((it as JsonPrimitive).content.toInt()) }
    if (settings["autoScanCronExpression"] == JsonPrimitive(false)) fixed["autoScanCronExpression"] = JsonNull
    return o.with("settings", JsonObject(fixed))
}

@Composable
private fun LibrariesPage(nav: Nav) {
    val api = api() ?: return
    val task = rememberTask()
    Button({ nav.go("library-edit/new") }) { Text(L("New library")) }
    Remote("/api/libraries") { data ->
        val libraries = data.objects("libraries")
        fun reorder(i: Int, by: Int) = task("Order saved") {
            api.call("POST", "/api/libraries/order", JsonArray(libraries.moved(i, by).mapIndexed { n, l -> obj("id" to l.text("id"), "newOrder" to n + 1) }))
        }
        libraries.forEachIndexed { i, l ->
            val id = l.text("id")
            Line(l.text("name"), "${l.text("mediaType")} · ${l.objects("folders").joinToString { it.text("fullPath") }}", listOf(
                "Scan" to { task("Scan started") { api.call("POST", "/api/libraries/$id/scan") }; Unit },
                "Force rescan" to { task("Rescan started") { api.call("POST", "/api/libraries/$id/scan?force=1") }; Unit },
                "Match all books" to { task("Matching started") { api.call("GET", "/api/libraries/$id/matchall") }; Unit },
                "Match all authors" to { task("Authors matched") {
                    api.call("GET", "/api/libraries/$id/authors").objects("authors").forEach { a -> api.call("POST", "/api/authors/${a.text("id")}/match", obj("q" to a.text("name"))) }
                }; Unit },
                "Move up" to { reorder(i, -1); Unit }, "Move down" to { reorder(i, 1); Unit },
            )) { nav.go("library-edit/$id") }
        }
    }
}

@Composable
fun LibraryEdit(id: String, nav: Nav) {
    val api = api() ?: return
    val task = rememberTask()
    val creating = id == "new"
    var mediaType by remember { mutableStateOf("book") }
    var browsing by remember { mutableStateOf(false) }
    Page(if (creating) "New library" else "Edit library", nav) {
        @Composable
        fun editor(initial: JsonObject) {
            var value by remember(initial) { mutableStateOf(initial) }
            val type = value.text("mediaType")
            if (creating) Choice("Media type", type, listOf("book" to "Books", "podcast" to "Podcasts")) { value = value.with("mediaType", JsonPrimitive(it)); mediaType = it }
            Form(value, { value = it }, libraryFields(type))
            Header("Folders")
            value.objects("folders").forEach { folder ->
                Line(folder.text("fullPath"), menu = listOf("Remove" to { value = value.with("folders", JsonArray(value.objects("folders") - folder)) }))
            }
            OutlinedButton({ browsing = true }) { Text(L("Add folder")) }
            if (browsing) FolderBrowser({ browsing = false }) { path -> value = value.with("folders", JsonArray(value.objects("folders") + obj("fullPath" to path))); browsing = false }
            Button({
                task("Library saved") {
                    if (creating) api.call("POST", "/api/libraries", typedLibrary(value)) else api.call("PATCH", "/api/libraries/$id", typedLibrary(changes(initial, value)))
                    nav.back()
                }
            }, Modifier.fillMaxWidth(), enabled = value.text("name").isNotBlank() && value.objects("folders").isNotEmpty()) { Text(L("Save library")) }
        }
        if (creating) {
            val blank = remember { obj("name" to "", "mediaType" to "book", "icon" to "database", "provider" to "google", "folders" to emptyList<Any>(),
                "settings" to obj("coverAspectRatio" to 1, "metadataPrecedence" to PRECEDENCE)) }
            editor(blank)
        } else Remote("/api/libraries/$id") { data ->
            editor(data as JsonObject)
            Header("Maintenance")
            Buttons {
                Danger("Remove metadata.json files") { task("Removed") { api.call("POST", "/api/libraries/$id/remove-metadata?ext=json") } }
                Danger("Remove .abs files") { task("Removed") { api.call("POST", "/api/libraries/$id/remove-metadata?ext=abs") } }
                Danger("Remove items with issues", "Missing and invalid items are removed from the database.") { task("Removed") { api.call("DELETE", "/api/libraries/$id/issues") } }
                Danger("Delete library", "The library and its progress are deleted. Media files stay on disk.") { task("Library deleted") { api.call("DELETE", "/api/libraries/$id"); nav.back() } }
            }
        }
    }
}

@Composable
private fun FolderBrowser(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var path by remember { mutableStateOf("/") }
    Sheet("Server folder", onDismiss) {
        Text(path, Modifier.padding(vertical = 8.dp))
        Buttons {
            Button({ onPick(path) }, enabled = path != "/") { Text(L("Use this folder")) }
            if (path != "/") OutlinedButton({ path = path.substringBeforeLast('/').ifEmpty { "/" } }) { Text(L("Up")) }
        }
        androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 360.dp)) {
            item {
                val api = api() ?: return@item
                Remote("/api/filesystem?path=${api.query(path)}&level=0") { data ->
                    Column { data.objects("directories").forEach { d -> Line(d.text("dirname")) { path = d.text("path") } } }
                }
            }
        }
    }
}

// ---- users

private val PERMISSIONS = listOf("download" to "Download", "update" to "Edit items", "delete" to "Delete", "upload" to "Upload", "createEreader" to "Create e-reader devices",
    "accessExplicitContent" to "See explicit content", "accessAllLibraries" to "All libraries", "accessAllTags" to "All tags", "selectedTagsNotAccessible" to "Selected tags are blocked instead")

@Composable
private fun UsersPage(nav: Nav) {
    Button({ nav.go("user-edit/new") }) { Text(L("New user")) }
    Remote("/api/users/online") { data ->
        val online = data.objects("usersOnline").map { it.text("id") }.toSet()
        Remote("/api/users") { users ->
            Column {
                users.objects("users").forEach { u ->
                    val seen = u.long("lastSeen")
                    Line(u.text("username") + if (u.text("id") in online) " ● online" else "",
                        listOfNotNull(u.text("type"), if (u.bool("isActive")) null else "disabled", if (seen > 0) "last seen ${formatDate(seen)}" else null).joinToString(" · ")) {
                        nav.go("user-edit/${u.text("id")}")
                    }
                }
            }
        }
    }
}

@Composable
fun UserEdit(id: String, nav: Nav) {
    val api = api() ?: return
    val task = rememberTask()
    val creating = id == "new"
    Page(if (creating) "New user" else "Edit user", nav) {
        @Composable
        fun editor(initial: JsonObject) {
            var value by remember(initial) { mutableStateOf(initial) }
            Form(value, { value = it }, buildList {
                add(Field("username", "Username"))
                add(Field("password", if (creating) "Password" else "New password (blank = unchanged)", Kind.SECRET))
                if (initial.text("type") != "root") {
                    add(Field("type", "Account type", Kind.CHOICE, listOf("guest" to "Guest", "user" to "User", "admin" to "Admin")))
                    add(Field("isActive", "Enabled", Kind.BOOL))
                    PERMISSIONS.forEach { (key, label) -> add(Field("permissions.$key", label, Kind.BOOL)) }
                }
            })
            if (!value.bool("permissions.accessAllLibraries") && initial.text("type") != "root") Remote("/api/libraries") { data ->
                Column {
                    Note("Libraries this user may open")
                    val allowed = value.strings("librariesAccessible")
                    data.objects("libraries").forEach { l ->
                        val lid = l.text("id")
                        Toggle(l.text("name"), lid in allowed) { on -> value = value.with("librariesAccessible", element(if (on) allowed + lid else allowed - lid)) }
                    }
                }
            }
            if (!value.bool("permissions.accessAllTags") && initial.text("type") != "root") {
                var tags by remember { mutableStateOf(value.strings("itemTagsSelected").joinToString(", ")) }
                Input("Selected tags", tags, { tags = it; value = value.with("itemTagsSelected", element(splitList(it))) })
            }
            Button({
                task("User saved") {
                    val body = if (creating) value else changes(initial, value)
                    // Access lists live at the top level of the update.
                    if (creating) api.call("POST", "/api/users", body) else api.call("PATCH", "/api/users/$id", body)
                    nav.back()
                }
            }, Modifier.fillMaxWidth(), enabled = value.text("username").isNotBlank() && value != initial) { Text(L("Save user")) }
        }
        if (creating) editor(remember { obj("username" to "", "password" to "", "type" to "user", "isActive" to true,
            "permissions" to obj("download" to true, "accessAllLibraries" to true, "accessAllTags" to true), "librariesAccessible" to emptyList<Any>(), "itemTagsSelected" to emptyList<Any>()) })
        else Remote("/api/users/$id") { data ->
            editor(data as JsonObject)
            Buttons {
                if (data.bool("hasOpenIDLink")) Danger("Unlink OpenID") { task("Unlinked") { api.call("PATCH", "/api/users/$id/openid-unlink") } }
                if (data.text("type") != "root") Danger("Delete user") { task("User deleted") { api.call("DELETE", "/api/users/$id"); nav.back() } }
            }
            Header("Listening")
            Remote("/api/users/$id/listening-stats") { stats -> Note("Total listened: ${formatClock(stats.long("totalTime") * 1000)}") }
            Remote("/api/users/$id/listening-sessions?itemsPerPage=10") { page -> Column { page.objects("sessions").forEach { SessionLine(it) } } }
            Header("Media progress")
            data.objects("mediaProgress").sortedByDescending { it.long("lastUpdate") }.take(30).forEach {
                Line(it.text("displayTitle").ifEmpty { it.text("libraryItemId") }, if (it.bool("isFinished")) "Finished" else "${(it.double("progress") * 100).toInt()}% · ${formatDate(it.long("lastUpdate"))}")
            }
        }
    }
}

@Composable
fun SessionLine(s: JsonObject, menu: List<Pair<String, () -> Unit>> = emptyList(), onClick: (() -> Unit)? = null) =
    Line(s.text("displayTitle"), listOf(s.text("user.username"), "${formatClock(s.long("timeListening") * 1000)} listened", formatDate(s.long("updatedAt")), s.text("deviceInfo.deviceName").ifEmpty { s.text("deviceInfo.clientName") })
        .filter { it.isNotEmpty() }.joinToString(" · "), menu, onClick = onClick)

@Composable
private fun SessionsPage() {
    val api = api() ?: return
    val task = rememberTask()
    var page by remember { mutableIntStateOf(0) }
    var user by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var detail by remember { mutableStateOf<JsonObject?>(null) }
    Remote("/api/users") { data ->
        Choice("User", user, listOf("" to "All users") + data.objects("users").map { it.text("id") to it.text("username") }) { user = it; page = 0 }
    }
    Remote("/api/sessions/open") { open ->
        Column { if (open.objects("sessions").isNotEmpty()) { Header("Open now"); open.objects("sessions").forEach { SessionLine(it) { detail = it } } } }
    }
    Header("History")
    Remote("/api/sessions?itemsPerPage=20&page=$page" + if (user.isNotEmpty()) "&user=$user" else "") { data ->
        Column {
            data.objects("sessions").forEach { s ->
                val id = s.text("id")
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(id in selected, { selected = if (it) selected + id else selected - id })
                    SessionLine(s) { detail = s }
                }
            }
            Row {
                TextButton({ page-- }, enabled = page > 0) { Text(L("Previous")) }
                Text("${page + 1} / ${data.long("numPages").coerceAtLeast(1)}", Modifier.padding(12.dp))
                TextButton({ page++ }, enabled = page + 1 < data.long("numPages")) { Text(L("Next")) }
            }
        }
    }
    if (selected.isNotEmpty()) Danger("Delete ${selected.size} sessions") {
        task("Sessions deleted") { api.call("POST", "/api/sessions/batch/delete", obj("sessions" to selected.toList())); selected = emptySet() }
    }
    detail?.let { s ->
        Sheet(s.text("displayTitle"), { detail = null }) {
            Note("${s.text("displayAuthor")}\nStarted ${formatDate(s.long("startedAt"))}, updated ${formatDate(s.long("updatedAt"))}\n" +
                "Position ${formatClock(s.long("startTime") * 1000)} → ${formatClock(s.long("currentTime") * 1000)} of ${formatClock(s.long("duration") * 1000)}\n" +
                "Listened ${formatClock(s.long("timeListening") * 1000)}\nPlay method ${s.text("playMethod")}, player ${s.text("mediaPlayer")}\n" +
                "Device ${s.text("deviceInfo.manufacturer")} ${s.text("deviceInfo.model")} ${s.text("deviceInfo.clientName")} ${s.text("deviceInfo.clientVersion")}")
            Danger("Delete session") { task("Session deleted") { api.call("DELETE", "/api/sessions/${s.text("id")}"); detail = null } }
        }
    }
}

@Composable
private fun BackupsPage() {
    val api = api() ?: return
    val context = LocalContext.current
    val task = rememberTask()
    var saving by remember { mutableStateOf("") }
    var applying by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) task("Backup saved to device") { context.contentResolver.openOutputStream(uri)!!.use { api.download("/api/backups/$saving/download", it) } }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) task("Backup uploaded") { api.upload("/api/backups/upload", emptyMap(), listOf(uploadPart(context, uri, "file", "backup.audiobookshelf"))) }
    }
    Buttons {
        Button({ task("Backup created") { api.call("POST", "/api/backups") } }) { Text(L("Back up now")) }
        OutlinedButton({ picker.launch("*/*") }) { Text(L("Upload backup")) }
    }
    Remote("/api/backups") { data ->
        Column {
            Note("Location: ${data.text("backupLocation")}")
            data.objects("backups").forEach { b ->
                val id = b.text("id")
                Line(formatDate(b.long("createdAt")), "${formatSize(b.long("fileSize"))} · ${b.text("filename")}", listOf(
                    "Download" to { saving = id; saver.launch(b.text("filename")) }, "Restore" to { applying = id }, "Delete" to { deleting = id },
                ))
            }
        }
    }
    applying?.let { id -> Confirm("Restore backup", "Server data is replaced with this backup and the server restarts.", "Restore", { applying = null }) { task("Restore started") { api.call("GET", "/api/backups/$id/apply") } } }
    deleting?.let { id -> Confirm("Delete backup", "This cannot be undone.", "Delete", { deleting = null }) { task("Backup deleted") { api.call("DELETE", "/api/backups/$id") } } }
    Header("Schedule and retention")
    var settings by remember { mutableStateOf<JsonObject?>(null) }
    LaunchedEffect(Unit) { runCatching { api.call("POST", "/api/authorize").at("serverSettings") as JsonObject }.onSuccess { settings = it } }
    settings?.let { s ->
        val initial = JsonObject(s.filterKeys { it in setOf("backupSchedule", "backupsToKeep", "maxBackupSize") })
        SaveForm(initial, listOf(Field("backupSchedule", "Schedule", Kind.CRON), Field("backupsToKeep", "Backups to keep", Kind.NUMBER), Field("maxBackupSize", "Max size (GB)", Kind.NUMBER))) { changed, _ ->
            api.call("PATCH", "/api/settings", changed)
        }
        var path by remember { mutableStateOf(s.text("backupPath")) }
        Input("Backup path", path, { path = it })
        Button({ task("Path saved") { api.call("PATCH", "/api/backups/path", obj("path" to path)) } }, enabled = path != s.text("backupPath")) { Text(L("Save path")) }
    }
}

private val LOG_LEVELS = listOf("0" to "Trace", "1" to "Debug", "2" to "Info", "3" to "Warn", "4" to "Error")

@Composable
private fun LogPage() {
    val api = api() ?: return
    val context = LocalContext.current
    var level by remember { mutableStateOf("2") }
    var lines by remember { mutableStateOf(emptyList<JsonObject>()) }
    // Polled while the screen is open.
    LaunchedEffect(Unit) {
        while (true) {
            runCatching { api.call("GET", "/api/logger-data").objects("currentDailyLogs") }.onSuccess { lines = it }.onFailure { message.value = it.message }
            kotlinx.coroutines.delay(5000)
        }
    }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { w -> lines.forEach { w.appendLine("${it.text("timestamp")} ${it.text("levelName")} ${it.text("message")}") } }
    }
    Choice("Show from level", level, LOG_LEVELS) { level = it }
    OutlinedButton({ saver.launch("server-log.txt") }) { Text(L("Save today's log")) }
    lines.filter { it.long("level") >= level.toInt() }.takeLast(300).asReversed().forEach {
        Text("${it.text("timestamp").substringAfter(' ')} ${it.text("levelName")}  ${it.text("message")}", style = MaterialTheme.typography.bodySmall,
            color = if (it.long("level") >= 4) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun NotificationsPage() {
    val api = api() ?: return
    val task = rememberTask()
    var editing by remember { mutableStateOf<JsonObject?>(null) }
    Remote("/api/notifications") { data ->
        val settings = data.at("settings") as JsonObject
        val events = data.objects("data.events")
        val current = editing
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (current != null) {
                var value by remember(current) { mutableStateOf(current) }
                Form(value, { value = it }, listOf(Field("eventName", "Event", Kind.CHOICE, events.map { it.text("name") to it.text("name") }),
                    Field("urls", "Apprise URLs (comma separated)", Kind.LIST), Field("titleTemplate", "Title"), Field("bodyTemplate", "Body", Kind.LONG),
                    Field("type", "Type", Kind.CHOICE, listOf("info", "success", "warning", "failure").map { it to it }), Field("enabled", "Enabled", Kind.BOOL)))
                val event = events.firstOrNull { it.text("name") == value.text("eventName") }
                if (event?.bool("requiresLibrary") == true) Remote("/api/libraries") { libs ->
                    Choice("Library", value.text("libraryId"), listOf("" to "Any") + libs.objects("libraries").map { it.text("id") to it.text("name") }) {
                        value = value.with("libraryId", if (it.isEmpty()) JsonNull else JsonPrimitive(it))
                    }
                }
                event?.let { Note("Variables: " + it.strings("variables").joinToString { v -> "{{$v}}" }) }
                Buttons {
                    Button({
                        task("Notification saved") {
                            val id = current.text("id")
                            if (id.isEmpty()) api.call("POST", "/api/notifications", value) else api.call("PATCH", "/api/notifications/$id", value)
                            editing = null
                        }
                    }, enabled = value.text("eventName").isNotEmpty() && value.strings("urls").isNotEmpty()) { Text(L("Save")) }
                    OutlinedButton({ editing = null }) { Text(L("Cancel")) }
                }
            } else {
                SaveForm(JsonObject(settings.filterKeys { it in setOf("appriseApiUrl", "maxFailedAttempts", "maxNotificationQueue") }),
                    listOf(Field("appriseApiUrl", "Apprise API URL"), Field("maxFailedAttempts", "Max failed attempts", Kind.NUMBER), Field("maxNotificationQueue", "Max queue size", Kind.NUMBER))) { _, all ->
                    api.call("PATCH", "/api/notifications", all)
                }
                Buttons {
                    Button({
                        val first = events.firstOrNull()
                        editing = obj("eventName" to first?.text("name"), "urls" to emptyList<Any>(), "titleTemplate" to first?.text("defaults.title"),
                            "bodyTemplate" to first?.text("defaults.body"), "type" to "info", "enabled" to true)
                    }) { Text(L("New notification")) }
                    OutlinedButton({ task("Test event sent") { api.call("GET", "/api/notifications/test") } }) { Text(L("Global test")) }
                }
                settings.objects("notifications").forEach { n ->
                    val id = n.text("id")
                    Line(n.text("eventName"), (if (n.bool("enabled")) "Enabled" else "Disabled") + " · " + n.strings("urls").size + " URL(s)", listOf(
                        "Edit" to { editing = n }, "Test" to { task("Test sent") { api.call("GET", "/api/notifications/$id/test") }; Unit },
                        "Delete" to { task("Deleted") { api.call("DELETE", "/api/notifications/$id") }; Unit },
                    )) { editing = n }
                }
            }
        }
    }
}

@Composable
private fun EmailPage() {
    val api = api() ?: return
    val task = rememberTask()
    Remote("/api/emails/settings") { data ->
        val settings = data.at("settings") as JsonObject
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Header("SMTP")
            SaveForm(JsonObject(settings - "ereaderDevices" - "id"), listOf(Field("host", "Host"), Field("port", "Port", Kind.NUMBER), Field("secure", "Secure (TLS)", Kind.BOOL),
                Field("rejectUnauthorized", "Reject invalid certificates", Kind.BOOL), Field("user", "Username"), Field("pass", "Password", Kind.SECRET),
                Field("fromAddress", "From address"), Field("testAddress", "Test address"))) { changed, _ -> api.call("PATCH", "/api/emails/settings", changed) }
            OutlinedButton({ task("Test email sent") { api.call("POST", "/api/emails/test") } }) { Text(L("Send test email")) }
            Header("E-reader devices")
            Remote("/api/users") { users ->
                DeviceList(settings.objects("ereaderDevices"), users.objects("users").map { it.text("id") to it.text("username") }) { devices ->
                    api.call("POST", "/api/emails/ereader-devices", obj("ereaderDevices" to devices))
                }
            }
        }
    }
}

private val AVAILABILITY = listOf("adminOrUp" to "Admins", "userOrUp" to "Users and admins", "guestOrUp" to "Everyone", "specificUsers" to "Chosen users")

/** Add, edit and delete e-reader devices. With [users] the admin also sets who may use each one. */
@Composable
fun DeviceList(devices: List<JsonObject>, users: List<Pair<String, String>>?, ownId: String = "", save: suspend (List<JsonObject>) -> Unit) {
    val task = rememberTask()
    var editing by remember { mutableStateOf<Int?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        devices.forEachIndexed { i, d ->
            Line(d.text("name"), d.text("email"), listOf("Edit" to { editing = i }, "Delete" to { task("Device removed") { save(devices.filterIndexed { j, _ -> j != i }) }; Unit })) { editing = i }
        }
        OutlinedButton({ editing = -1 }) { Text(L("Add device")) }
        editing?.let { index ->
            var value by remember(index) {
                mutableStateOf(devices.getOrNull(index) ?: obj("name" to "", "email" to "", "availabilityOption" to if (users == null) "specificUsers" else "adminOrUp",
                    "users" to if (users == null) listOf(ownId) else emptyList<String>()))
            }
            Form(value, { value = it }, listOf(Field("name", "Name"), Field("email", "Email")) +
                if (users == null) emptyList() else listOf(Field("availabilityOption", "Available to", Kind.CHOICE, AVAILABILITY)))
            if (users != null && value.text("availabilityOption") == "specificUsers") {
                val chosen = value.strings("users")
                users.forEach { (id, name) -> Toggle(name, id in chosen) { on -> value = value.with("users", element(if (on) chosen + id else chosen - id)) } }
            }
            Buttons {
                Button({
                    task("Device saved") { save(if (index < 0) devices + value else devices.mapIndexed { j, d -> if (j == index) value else d }); editing = null }
                }, enabled = value.text("name").isNotBlank() && '@' in value.text("email")) { Text(L("Save device")) }
                TextButton({ editing = null }) { Text(L("Cancel")) }
            }
        }
    }
}

@Composable
private fun FeedsPage() {
    val api = api() ?: return
    val task = rememberTask()
    Remote("/api/feeds") { data ->
        val feeds = data.objects("feeds")
        Column {
            if (feeds.isEmpty()) Note("No open feeds")
            feeds.forEach { f ->
                Line(f.text("meta.title").ifEmpty { f.text("slug") }, "${f.text("entityType")} · ${f.text("feedUrl")}",
                    listOf("Close feed" to { task("Feed closed") { api.call("POST", "/api/feeds/${f.text("id")}/close") }; Unit }))
            }
        }
    }
}

@Composable
private fun ApiKeysPage() {
    val api = api() ?: return
    val task = rememberTask()
    var name by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var days by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf<String?>(null) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    Remote("/api/api-keys") { data ->
        Column {
            data.objects("apiKeys").forEach { k ->
                val id = k.text("id")
                val active = k.bool("isActive")
                Line(k.text("name"), listOf(k.text("user.username"), if (active) "enabled" else "disabled",
                    k.text("expiresAt").let { if (it.isEmpty()) "never expires" else "expires ${it.take(10)}" }).joinToString(" · "), listOf(
                    (if (active) "Disable" else "Enable") to { task { api.call("PATCH", "/api/api-keys/$id", obj("isActive" to !active)) }; Unit },
                    "Delete" to { task("Key deleted") { api.call("DELETE", "/api/api-keys/$id") }; Unit },
                ))
            }
        }
    }
    Header("New key")
    Input("Name", name, { name = it })
    Remote("/api/users") { data -> Choice("Acts as user", user, data.objects("users").map { it.text("id") to it.text("username") }) { user = it } }
    Input("Expires in days (blank = never)", days, { days = it.filter(Char::isDigit).take(4) }, number = true)
    Button({
        task {
            val body = buildMap<String, Any?> {
                put("name", name.trim()); put("userId", user); put("isActive", true)
                days.toLongOrNull()?.takeIf { it > 0 }?.let { put("expiresIn", it * 86_400) }
            }
            shown = api.call("POST", "/api/api-keys", JsonObject(body.mapValues { element(it.value) })).text("apiKey.apiKey")
            name = ""
        }
    }, enabled = name.isNotBlank() && user.isNotEmpty()) { Text(L("Create")) }
    shown?.let { key ->
        AlertDialog({}, title = { Text(L("Copy this key now")) }, text = { Column { Text(L("It is not shown again.")); Text(key, style = MaterialTheme.typography.bodySmall) } },
            confirmButton = { TextButton({ clipboard.setText(androidx.compose.ui.text.AnnotatedString(key)) }) { Text(L("Copy")) } },
            dismissButton = { TextButton({ shown = null }) { Text(L("Done")) } })
    }
}

@Composable
private fun AuthPage() {
    val api = api() ?: return
    val task = rememberTask()
    Remote("/api/auth-settings") { data ->
        val initial = data as JsonObject
        var value by remember(initial) { mutableStateOf(initial) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val methods = value.strings("authActiveAuthMethods")
            fun method(name: String, on: Boolean) { value = value.with("authActiveAuthMethods", element(if (on) methods + name else methods - name)) }
            Toggle("Password login", "local" in methods) { method("local", it) }
            Form(value, { value = it }, listOf(Field("authLoginCustomMessage", "Login page message", Kind.LONG)))
            Toggle("OpenID Connect login", "openid" in methods) { method("openid", it) }
            if ("openid" in methods) {
                Button({
                    task {
                        val found = api.call("GET", "/auth/openid/config?issuer=${api.query(value.text("authOpenIDIssuerURL"))}") as JsonObject
                        mapOf("authorization_endpoint" to "authOpenIDAuthorizationURL", "token_endpoint" to "authOpenIDTokenURL", "userinfo_endpoint" to "authOpenIDUserInfoURL",
                            "jwks_uri" to "authOpenIDJwksURL", "end_session_endpoint" to "authOpenIDLogoutURL", "issuer" to "authOpenIDIssuerURL").forEach { (from, to) ->
                            found[from]?.let { value = value.with(to, it) }
                        }
                    }
                }, enabled = value.text("authOpenIDIssuerURL").isNotBlank()) { Text(L("Discover from issuer URL")) }
                // Keyed so fields filled by discovery are redrawn.
                key(value.text("authOpenIDAuthorizationURL")) {
                    Form(value, { value = it }, listOf(
                        Field("authOpenIDIssuerURL", "Issuer URL"), Field("authOpenIDAuthorizationURL", "Authorize URL"), Field("authOpenIDTokenURL", "Token URL"),
                        Field("authOpenIDUserInfoURL", "Userinfo URL"), Field("authOpenIDJwksURL", "JWKS URL"), Field("authOpenIDLogoutURL", "Logout URL"),
                        Field("authOpenIDClientID", "Client ID"), Field("authOpenIDClientSecret", "Client secret", Kind.SECRET), Field("authOpenIDTokenSigningAlgorithm", "Signing algorithm"),
                        Field("authOpenIDButtonText", "Button text"), Field("authOpenIDAutoLaunch", "Auto-launch", Kind.BOOL), Field("authOpenIDAutoRegister", "Auto-register users", Kind.BOOL),
                        Field("authOpenIDMatchExistingBy", "Match existing users by", Kind.CHOICE, listOf("" to "Nothing", "email" to "Email", "username" to "Username")),
                        Field("authOpenIDMobileRedirectURIs", "Mobile redirect URIs", Kind.LIST), Field("authOpenIDGroupClaim", "Group claim"), Field("authOpenIDAdvancedPermsClaim", "Advanced permissions claim"),
                    ))
                }
            }
            Button({ task("Authentication settings saved") { api.call("PATCH", "/api/auth-settings", changes(initial, value)) } },
                Modifier.fillMaxWidth(), enabled = value != initial && value.strings("authActiveAuthMethods").isNotEmpty()) { Text(L("Save")) }
        }
    }
}

private fun base64Path(api: org.abs.network.AbsApi, value: String) = api.query(java.util.Base64.getEncoder().encodeToString(value.toByteArray()))

@Composable
private fun MetadataPage() {
    val api = api() ?: return
    val task = rememberTask()
    var renaming by remember { mutableStateOf<Pair<String, String>?>(null) }
    listOf("tags" to "tag", "genres" to "genre").forEach { (plural, single) ->
        Header(plural.replaceFirstChar(Char::uppercase))
        Remote("/api/$plural") { data ->
            val values = data.strings(plural)
            Column {
                if (values.isEmpty()) Note("None")
                values.forEach { v ->
                    Line(v, menu = listOf("Rename" to { renaming = single to v }, "Delete" to { task("Deleted") { api.call("DELETE", "/api/$plural/${base64Path(api, v)}") }; Unit }))
                }
            }
        }
    }
    renaming?.let { (kind, old) ->
        TextPrompt("Rename $kind", old, { renaming = null }) { new ->
            task("Renamed") { api.call("POST", "/api/${kind}s/rename", obj(kind to old, "new${kind.replaceFirstChar(Char::uppercase)}" to new)) }
        }
    }
    Header("Custom metadata providers")
    Remote("/api/custom-metadata-providers") { data ->
        Column {
            data.objects("providers").forEach { p ->
                Line(p.text("name"), "${p.text("mediaType")} · ${p.text("url")}", listOf("Remove" to { task("Removed") { api.call("DELETE", "/api/custom-metadata-providers/${p.text("id")}") }; Unit }))
            }
        }
    }
    var provider by remember { mutableStateOf(obj("name" to "", "url" to "", "mediaType" to "book", "authHeaderValue" to "")) }
    Form(provider, { provider = it }, listOf(Field("name", "Name"), Field("url", "URL"), Field("authHeaderValue", "Authorization header", Kind.SECRET)))
    Button({ task("Provider added") { api.call("POST", "/api/custom-metadata-providers", provider) } },
        enabled = provider.text("name").isNotBlank() && provider.text("url").isNotBlank()) { Text(L("Add provider")) }
}

@Composable
private fun ServerStatsPage() {
    Remote("/api/stats/server") { data ->
        Column {
            listOf("total" to "Everything", "books" to "Books", "podcasts" to "Podcasts").forEach { (key, label) ->
                Line(label, "${data.long("$key.numItems")} items · ${data.long("$key.numAudioFiles")} audio files · ${formatSize(data.long("$key.totalSize"))}")
            }
        }
    }
    val year = java.time.LocalDate.now().let { if (it.monthValue == 12) it.year else it.year - 1 }
    Header("$year in review (server)")
    Remote("/api/stats/year/$year") { data ->
        Column {
            Note("${data.long("numBooksAdded")} books added · ${data.long("numAuthorsAdded")} authors added · ${formatSize(data.long("totalBooksAddedSize"))}")
            Note("${data.long("numListeningSessions")} sessions · ${formatClock(data.long("totalListeningTime") * 1000)} listened")
            data.objects("topAuthors").take(5).forEach { Line(it.text("name"), formatClock(it.long("time") * 1000)) }
        }
    }
}
