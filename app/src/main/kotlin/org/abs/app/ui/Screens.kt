package org.abs.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import org.abs.app.data.Loaded
import org.abs.app.downloads.DownloadState
import org.abs.app.graph
import org.abs.model.*
import java.io.File

@Composable
fun DownloadsScreen(nav: Nav) {
    val graph = LocalContext.current.graph
    val all = downloads()
    val progress = progressMap()
    val here = graph.session()?.repo?.scope
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            graph.scope.launch {
                message.value = L("Scanning folder…")
                val (linked, other) = org.abs.app.downloads.importFolder(context, uri)
                message.value = "Imported ${linked + other} books ($linked linked to the server)"
            }
        }
    }
    Column {
        BackBar(tr("ButtonDownloads", "Downloads"), nav::back) { TextButton({ picker.launch(null) }, enabled = graph.session() != null) { Text(L("Import folder")) } }
        if (all.isEmpty()) Empty(tr("MessageNoDownloads", "No downloads"))
        val done = all.filter { it.state == DownloadState.DONE }
        val active = all - done.toSet()
        LazyColumn {
            if (active.isNotEmpty()) item { Text(tr("LabelDownloading", "Downloading"), Modifier.padding(12.dp), style = MaterialTheme.typography.titleMedium) }
            items(active) { d ->
                Column {
                    Row2(d.job.item.title, "${d.state.name.lowercase()} · ${formatSize(d.doneBytes)} / ${formatSize(d.totalBytes)} · ${d.job.files.size} files", trailing = {
                        Row {
                            if (d.state == DownloadState.FAILED) IconButton({ graph.downloads.start(d.scope, d.key, graph.settings.value.downloadCellular != CellularPolicy.NEVER) }) { Icon(Icons.Filled.Refresh, L("Retry")) }
                            IconButton({ scope.launch { graph.downloads.delete(d.scope, d.key) } }) { Icon(Icons.Filled.Close, L("Cancel download")) }
                        }
                    }) {}
                    if (d.totalBytes > 0) LinearProgressIndicator({ d.doneBytes.toFloat() / d.totalBytes }, Modifier.fillMaxWidth())
                }
            }
            listOf("book" to "Books", "podcast" to "Podcast episodes").forEach { (type, label) ->
                val list = done.filter { it.job.item.mediaType == type }
                if (list.isNotEmpty()) item { Text("$label · ${formatSize(list.sumOf { it.job.item.size })}", Modifier.padding(12.dp), style = MaterialTheme.typography.titleMedium) }
                items(list, key = { it.scope + it.key }) { d -> DownloadRow(d, progress[d.key].takeIf { d.scope == here }, nav) }
            }
        }
    }
}

@Composable
private fun DownloadRow(d: org.abs.app.downloads.DownloadStatus, progress: MediaProgress?, nav: Nav) {
    val item = d.job.item
    val zoom = zoomSource()
    Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.combined({ zoom.tap(); nav.go("local/${nav.enc(d.scope)}/${nav.enc(d.key)}") }).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            ArtCover(item.coverPath?.let(::File), "", Modifier.size(96.dp, 120.dp), zoom.modifier, corner = 8.dp)
            Column(Modifier.weight(1f).padding(start = 16.dp), Arrangement.spacedBy(4.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                Text(item.author, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${item.tracks.size} tracks · ${formatSize(item.size)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                progressText(progress)?.let {
                    LinearProgressIndicator({ if (progress!!.isFinished) 1f else progress.progress.toFloat() }, Modifier.fillMaxWidth().padding(top = 4.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
fun LocalItemScreen(scopeId: String, key: String, nav: Nav) {
    val graph = LocalContext.current.graph
    val all = downloads()
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf<String?>(null) }
    val chaptersOpen = remember { mutableStateOf(false) }
    val tracksOpen = remember { mutableStateOf(false) }
    val status = all.firstOrNull { it.scope == scopeId && it.key == key }
    val item = status?.job?.item
    // Description, series and so on come from the server's (cached) record, when there is one.
    val repo = graph.session()?.repo?.takeIf { it.scope == scopeId }
    val server by load(item?.itemId) { item?.let { repo?.item(it.itemId) } ?: error("") }
    val record = (server as? LoadState.Ready)?.value
    val progress = progressMap()
    val mine = if (repo != null) progress[key] else null
    fun play(at: Double? = null) { item?.let { scope.launch { nav.ensureService(); graph.player.play(it.itemId, it.episodeId, at) } } }
    LazyColumn(Modifier.fillMaxSize()) {
        item { BackBar("", nav::back) }
        if (item == null) return@LazyColumn
        item {
            val missing = remember(item) { graph.downloads.missing(item) }
            val shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
            Column(Modifier.padding(16.dp), Arrangement.spacedBy(6.dp)) {
                CoverHeader(item.coverPath?.let(::File) ?: "", item.title)
                Text(item.title, Modifier.fillMaxWidth(), style = MaterialTheme.typography.headlineSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                (item.podcastTitle ?: item.author.takeIf { record == null })?.takeIf { it.isNotEmpty() }?.let { Text(it, Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
                if (missing.isNotEmpty()) Text("${missing.size} file(s) are missing. Delete and download again.", color = MaterialTheme.colorScheme.error)
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (item.tracks.isNotEmpty()) Button({ play() }, Modifier.weight(1f).height(48.dp), shape = shape) {
                        Icon(Icons.Filled.PlayArrow, null)
                        Text(tr("ButtonPlay", "Play"), maxLines = 1)
                    }
                    if (item.ebookPath != null) OutlinedButton({ nav.go("reader/${item.itemId}") },
                        if (item.tracks.isNotEmpty()) Modifier.height(48.dp) else Modifier.weight(1f).height(48.dp), shape = shape) { Text(tr("ButtonRead", "Read")) }
                    if (item.tracks.isEmpty() && item.ebookPath == null) Spacer(Modifier.weight(1f))
                    FilledTonalIconButton({ nav.go("item/${item.itemId}") }, Modifier.size(48.dp), shape = shape) { Icon(Icons.Filled.Cloud, L("Server item")) }
                    FilledTonalIconButton({ confirm = "" }, Modifier.size(48.dp), shape = shape) { Icon(Icons.Filled.Delete, tr("ButtonDelete", "Delete")) }
                }
                mine?.takeIf { it.isFinished || it.progress > 0 }?.let {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("${tr("LabelYourProgress", "Your progress")}: ${if (it.isFinished) 100 else (it.progress * 100).toInt()}%", style = MaterialTheme.typography.titleSmall)
                            if (!it.isFinished) Text("${formatLength(it.duration - it.currentTime)} remaining", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Text(if (status.job.folder != null) "Saved in a chosen folder" else "Saved in app storage", style = MaterialTheme.typography.bodySmall)
                if (record != null) Details(record, record.media.episodes.firstOrNull { it.id == item.episodeId }, nav)
                else {
                    if (item.duration > 0) Fact(tr("LabelDuration", "Duration"), formatLength(item.duration))
                    Fact(tr("LabelSize", "Size"), formatSize(item.size))
                }
            }
        }
        if (item.chapters.isNotEmpty()) section("HeaderChapters", "Chapters", item.chapters, chaptersOpen, { it.title }, { formatClock((it.start * 1000).toLong()) }) { play(it.start) }
        if (item.tracks.isNotEmpty()) {
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).combined({ tracksOpen.value = !tracksOpen.value })) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${tr("HeaderAudioTracks", "Tracks")} (${item.tracks.size})", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Icon(if (tracksOpen.value) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, if (tracksOpen.value) "Collapse" else "Expand")
                    }
                }
            }
            if (tracksOpen.value) itemsIndexed(item.tracks, key = { _, t -> t.path }) { i, t ->
                Row2("${t.index}. ${t.title.ifEmpty { File(t.path).name }}", "${formatClock((t.duration * 1000).toLong())} · ${formatSize(t.size)}", trailing = {
                    Row {
                        IconButton({ scope.launch { graph.downloads.update(scopeId, item.reordered(i, i - 1)) } }, enabled = i > 0) { Icon(Icons.Filled.KeyboardArrowUp, L("Move up")) }
                        IconButton({ scope.launch { graph.downloads.update(scopeId, item.reordered(i, i + 1)) } }, enabled = i < item.tracks.lastIndex) { Icon(Icons.Filled.KeyboardArrowDown, L("Move down")) }
                        IconButton({ confirm = t.path }) { Icon(Icons.Filled.Delete, L("Delete file")) }
                    }
                }) {}
            }
        }
        item.ebookPath?.let { path -> item { Row2("Ebook", item.ebookFormat, trailing = { IconButton({ confirm = path }) { Icon(Icons.Filled.Delete, L("Delete file")) } }) {} } }
    }
    if (item != null) confirm?.let { path ->
        Confirm(tr("ButtonDelete", "Delete"), if (path.isEmpty()) "Delete the downloaded copy of ${item.title}?" else "Delete this file from the device?", tr("ButtonDelete", "Delete"), { confirm = null }) {
            scope.launch {
                graph.player.stop()
                if (path.isEmpty()) { graph.downloads.delete(scopeId, key); nav.back() } else graph.downloads.deleteTrack(scopeId, item, path)
            }
        }
    }
}

@Composable
fun SettingsScreen(nav: Nav) {
    val context = LocalContext.current
    val graph = context.graph
    val s by graph.settings.flow.collectAsState()
    fun set(change: (Settings) -> Settings) = graph.settings.update(change)
    val prefs = context.getSharedPreferences("download-folders", 0)
    var useFolder by remember { mutableStateOf(prefs.getBoolean("use-folder", false)) }

    @Composable fun header(text: String) = Text(L(text), Modifier.padding(top = 20.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    @Composable fun <T> choice(label: String, value: T, options: List<T>, name: (T) -> String, onPick: (T) -> Unit) {
        var open by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(L(label), Modifier.weight(1f))
            Box {
                TextButton({ open = true }) { Text(L(name(value))) }
                DropdownMenu(open, { open = false }) { options.forEach { o -> DropdownMenuItem({ Text(L(name(o))) }, { open = false; onPick(o) }) } }
            }
        }
    }
    fun enumName(e: Enum<*>) = e.name.lowercase().replace('_', ' ').replaceFirstChar(Char::uppercase)
    fun clock(m: Int) = "%02d:%02d".format(m / 60, m % 60)
    @Composable fun time(label: String, minute: Int, onPick: (Int) -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(L(label), Modifier.weight(1f))
            TextButton({ android.app.TimePickerDialog(context, { _, h, m -> onPick(h * 60 + m) }, minute / 60, minute % 60, true).show() }) { Text(clock(minute)) }
        }
    }

    Column {
        BackBar(tr("HeaderSettings", "Settings"), nav::back)
        LazyColumn(Modifier.padding(horizontal = 16.dp)) {
            item {
                header("Appearance")
                Toggle(tr("LabelBookshelfViewDetail", "Bookshelf view"), s.bookshelfView) { v -> set { it.copy(bookshelfView = v) } }
                choice(tr("LabelTheme", "Theme"), s.theme, ThemeMode.entries, ::enumName) { v -> set { it.copy(theme = v) } }
                Toggle("Dynamic color", s.dynamicColor) { v -> set { it.copy(dynamicColor = v) } }
                // Dynamic color takes its palette from the wallpaper, so picking an accent turns it off.
                choice("Accent color", s.accent, Accent.entries, { it.label }) { v -> set { it.copy(accent = v, dynamicColor = false) } }
                val locales = remember { context.assets.list("strings").orEmpty().map { it.removeSuffix(".json") }.sorted() }
                choice(tr("LabelLanguage", "Language"), s.language, listOf("") + locales, { if (it.isEmpty()) "System" else java.util.Locale.forLanguageTag(it.replace('_', '-')).displayName.ifEmpty { it } }) { v -> set { it.copy(language = v) } }
                choice(tr("LabelLockOrientation", "Lock orientation"), s.orientation, Orientation.entries, ::enumName) { v -> set { it.copy(orientation = v) } }
                choice(tr("LabelHapticFeedback", "Haptic feedback"), s.haptics, Haptics.entries, ::enumName) { v -> set { it.copy(haptics = v) } }

                Text(L("Visible tabs"), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
                listOf("home" to "Home", "library" to "Library", "serieslist" to "Series", "collections" to "Collections", "authors" to "Authors",
                    "playlists" to "Playlists", "latest" to "Latest (podcasts)", "add" to "Add (podcasts)").forEach { (route, label) ->
                    Toggle(label, route !in s.hiddenTabs) { v -> set { it.copy(hiddenTabs = if (v) it.hiddenTabs - route else it.hiddenTabs + route) } }
                }

                header(tr("HeaderPlaybackSettings", "Playback"))
                Toggle(tr("LabelDisableAutoRewind", "Disable auto rewind"), s.disableAutoRewind) { v -> set { it.copy(disableAutoRewind = v) } }
                val jumps = listOf(5, 10, 15, 30, 45, 60)
                choice(tr("LabelJumpBackwardsTime", "Jump backwards time"), s.jumpBackSec, jumps, { "$it s" }) { v -> set { it.copy(jumpBackSec = v) } }
                choice(tr("LabelJumpForwardsTime", "Jump forwards time"), s.jumpForwardSec, jumps, { "$it s" }) { v -> set { it.copy(jumpForwardSec = v) } }
                Toggle(tr("LabelEnableMp3IndexSeeking", "MP3 index seeking (after restart)"), s.mp3IndexSeeking) { v -> set { it.copy(mp3IndexSeeking = v) } }
                Toggle(tr("LabelAllowSeekingOnMediaControls", "Allow seeking on media controls"), s.seekOnMediaControls) { v -> set { it.copy(seekOnMediaControls = v) } }
                Toggle("Remember speed per book", s.perBookSpeed) { v -> set { it.copy(perBookSpeed = v) } }
                Toggle("Skip silence", s.skipSilence) { v -> set { it.copy(skipSilence = v) } }
                Toggle("Volume boost", s.volumeBoost) { v -> set { it.copy(volumeBoost = v) } }

                header("Sound")
                SoundControls()

                header(tr("HeaderSleepTimerSettings", "Sleep timer"))
                Stepper("Default length (min)", s.sleepDefaultMin, 5, 5..120) { v -> set { it.copy(sleepDefaultMin = v) } }
                Toggle("Disable fade out", s.sleepDisableFade) { v -> set { it.copy(sleepDisableFade = v) } }
                Toggle("Disable vibrate on reset", s.sleepDisableVibrate) { v -> set { it.copy(sleepDisableVibrate = v) } }
                Toggle("Disable shake to reset", s.disableShake) { v -> set { it.copy(disableShake = v) } }
                choice("Shake sensitivity", s.shakeSensitivity, ShakeSensitivity.entries, ::enumName) { v -> set { it.copy(shakeSensitivity = v) } }
                Toggle("Almost-done chime", s.sleepChime) { v -> set { it.copy(sleepChime = v) } }
                Toggle("Auto sleep timer", s.autoSleep) { v -> set { it.copy(autoSleep = v) } }
                if (s.autoSleep) {
                    time("Start time", s.autoSleepStartMinute) { v -> set { it.copy(autoSleepStartMinute = v) } }
                    time("End time", s.autoSleepEndMinute) { v -> set { it.copy(autoSleepEndMinute = v) } }
                    Toggle("Auto rewind after auto sleep", s.autoSleepRewind) { v -> set { it.copy(autoSleepRewind = v) } }
                    if (s.autoSleepRewind) Stepper("Rewind length (min)", s.autoSleepRewindMin, 1, 1..30) { v -> set { it.copy(autoSleepRewindMin = v) } }
                }

                header(tr("HeaderDataSettings", "Data"))
                choice("Download using cellular", s.downloadCellular, CellularPolicy.entries, ::enumName) { v -> set { it.copy(downloadCellular = v) } }
                choice("Stream using cellular", s.streamCellular, CellularPolicy.entries, ::enumName) { v -> set { it.copy(streamCellular = v) } }
                Toggle("Ask for a download folder", useFolder) { v -> useFolder = v; prefs.edit().clear().putBoolean("use-folder", v).apply() }
                Stepper("Auto-download next books in series", s.autoDownloadNext, 1, 0..5) { v -> set { it.copy(autoDownloadNext = v) } }

                header(tr("HeaderAndroidAutoSettings", "Android Auto"))
                choice("Group lists larger than", s.autoGroupingLimit, listOf(30, 50, 100, 200, 500, 1000), { "$it" }) { v -> set { it.copy(autoGroupingLimit = v) } }
                Toggle("Series sequence descending", s.autoSeriesDescending) { v -> set { it.copy(autoSeriesDescending = v) } }
                Spacer(Modifier.height(80.dp))
            }
        }
    }
}

@Composable
fun LogsScreen(nav: Nav) {
    val context = LocalContext.current
    val graph = context.graph
    val logs by remember { graph.dao.logs() }.collectAsState(emptyList())
    var level by remember { mutableStateOf("ALL") }
    val shown = logs.filter { level == "ALL" || it.level == level }
    val scope = rememberCoroutineScope()
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
    val device = "App $version · Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · server ${graph.connections.value.active?.version.orEmpty()}"
    Column {
        BackBar(tr("ButtonLogs", "Logs"), nav::back) {
            IconButton({
                val text = device + "\n" + shown.joinToString("\n") { "${java.time.Instant.ofEpochMilli(it.at)} ${it.level} ${it.tag}: ${it.message}" }
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, org.abs.network.maskSecrets(text.take(100_000))), "Share logs"))
            }) { Icon(Icons.Filled.Share, L("Share logs")) }
            IconButton({ scope.launch { graph.dao.clearLogs() } }) { Icon(Icons.Filled.Delete, L("Clear logs")) }
        }
        Text(device, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall)
        Row(Modifier.padding(8.dp)) { listOf("ALL", "INFO", "WARN", "ERROR").forEach { l -> FilterChip(level == l, { level = l }, { Text(l) }, Modifier.padding(end = 6.dp)) } }
        if (shown.isEmpty()) Empty("No logs")
        LazyColumn { items(shown, key = { it.id }) { Row2("${it.level} ${it.tag}", "${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it.at))}\n${it.message}") {} } }
    }
}

fun maskAddress(address: String) = address.replace(Regex("(://)[^/]+"), "$1••••••")

@Composable
fun AccountScreen(nav: Nav, onSwitch: () -> Unit) {
    val context = LocalContext.current
    val graph = context.graph
    val settings by graph.settings.flow.collectAsState()
    val connection = graph.connections.flow.collectAsState().value.active ?: return
    val scope = rememberCoroutineScope()
    Column {
        BackBar(tr("HeaderAccount", "Account"), nav::back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Text("${tr("LabelHost", "Host")}: ${if (settings.maskServerAddress) maskAddress(connection.address) else connection.address}")
            TextButton({ graph.settings.update { it.copy(maskServerAddress = !it.maskServerAddress) } }) { Text(if (settings.maskServerAddress) "Show address" else "Hide address") }
            Text("${tr("LabelUsername", "Username")}: ${connection.username}")
            Text("Server version: ${connection.version}")
            Button({ nav.go("account-extras") }, Modifier.fillMaxWidth()) { Text(L("Password, devices & sessions")) }
            OutlinedButton(onSwitch, Modifier.fillMaxWidth()) { Text(tr("ButtonSwitchServerUser", "Switch server / user")) }
            OutlinedButton({ openInBrowser(context, connection.address) }, Modifier.fillMaxWidth()) { Text(tr("ButtonGoToWebClient", "Go to web client")) }
            OutlinedButton({
                scope.launch {
                    graph.player.stop()
                    runCatching { graph.session()?.api?.logout(connection.refreshToken) }
                    graph.connections.modify(connection.id) { it.copy(accessToken = null, refreshToken = null) }
                    graph.connections.activate(null)
                    onSwitch()
                }
            }, Modifier.fillMaxWidth()) { Text(tr("ButtonDisconnect", "Disconnect")) }
        }
    }
}

@Composable
fun HistoryScreen(key: String, nav: Nav) {
    val repo = LocalContext.current.graph.session()?.repo ?: return
    val state by load(key) { Loaded(repo.history(key.substringBefore('/'), key.substringAfter('/', "").ifEmpty { null }), false) }
    val graph = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    Column {
        BackBar("History", nav::back)
        Content(state) { rows ->
            if (rows.isEmpty()) Empty("No history yet")
            else LazyColumn { items(rows) { h ->
                Row2("${h.event.replaceFirstChar(Char::uppercase)} at ${formatClock((h.position * 1000).toLong())}", java.text.DateFormat.getDateTimeInstance().format(java.util.Date(h.at))) {
                    scope.launch { startPlayback(nav, graph, key.substringBefore('/')) { graph.player.play(key.substringBefore('/'), key.substringAfter('/', "").ifEmpty { null }, h.position) } }
                }
            } }
        }
    }
}

@Composable
fun StatsScreen(nav: Nav) {
    val repo = LocalContext.current.graph.session()?.repo ?: return
    val stats by load(Unit) { repo.stats() }
    val progress = progressMap()
    Column {
        BackBar(tr("ButtonStats", "Stats"), nav::back)
        Content(stats) { raw ->
            val s = summarize(raw.totalTime, raw.days, java.time.LocalDate.now())
            LazyColumn(Modifier.padding(16.dp)) {
                item {
                    Text("${s.totalMinutes} ${tr("LabelStatsMinutesListening", "minutes listening")}", style = MaterialTheme.typography.headlineSmall)
                    Text("${s.daysListened} ${tr("LabelStatsDaysListened", "days listened")} · ${progress.values.count { it.isFinished }} ${tr("LabelStatsItemsFinished", "items finished")}")
                    Text(tr("HeaderStatsRecentSessions", "Last 7 days"), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium)
                    Row(Modifier.fillMaxWidth().height(140.dp), Arrangement.SpaceEvenly, Alignment.Bottom) {
                        s.lastWeek.forEach { (day, minutes) ->
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("$minutes", style = MaterialTheme.typography.labelSmall)
                                Box(Modifier.width(24.dp).height((90f * minutes / s.bestDayMinutes.coerceAtLeast(1)).dp.coerceAtLeast(2.dp)).background(MaterialTheme.colorScheme.primary))
                                Text(day.dayOfWeek.getDisplayName(java.time.format.TextStyle.NARROW, androidx.compose.ui.platform.LocalConfiguration.current.locales[0]))
                            }
                        }
                    }
                    Text("Week: ${s.weekMinutes} min · Best day: ${s.bestDayMinutes} min · Daily average: ${s.dailyAverageMinutes} min · Streak: ${s.streak} days")
                    val year = java.time.LocalDate.now().year
                    Row { listOf(year, year - 1).forEach { y -> TextButton({ nav.go("year/$y") }) { Text("$y in review") } } }
                    Text(L("Recent sessions"), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
                }
                items(raw.recentSessions) { r -> Row2(r.displayTitle, "${formatClock((r.timeListening * 1000).toLong())} · ${formatDate(r.updatedAt)}") { nav.go("item/${r.libraryItemId}") } }
            }
        }
    }
}

private fun shareImage(context: Context, title: String, lines: List<String>, square: Boolean) {
    val width = 1080
    val height = if (square) 1080 else 1920
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(0xFF1F3D33.toInt())
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF4E9D8.toInt(); textSize = 72f }
    canvas.drawText(title, 60f, 130f, paint)
    paint.textSize = 44f
    lines.forEachIndexed { i, line -> if (260f + i * 70 < height) canvas.drawText(line.take(44), 60f, 260f + i * 70, paint) }
    val file = File(context.cacheDir, "shared/year.png").apply { parentFile?.mkdirs() }
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
}

@Composable
fun YearScreen(year: Int, nav: Nav) {
    val context = LocalContext.current
    val repo = context.graph.session()?.repo ?: return
    var server by remember { mutableStateOf(false) }
    val me by load(Unit) { repo.me() }
    val state by load(year, server) {
        val lines = if (!server) repo.api.yearStats(year).let { y ->
            listOf("${(y.totalListeningTime / 3600).toInt()} hours listened", "${y.numBooksFinished} books finished", "${y.numBooksListened} books listened to",
                "${y.totalListeningSessions} listening sessions") + y.topAuthors.take(3).map { "Top author: ${it.name}" } + y.topGenres.take(3).map { "Top genre: ${it.genre}" }
        } else {
            val o = org.abs.network.AbsJson.parseToJsonElement(repo.api.getRaw("/api/stats/year/$year")).jsonObject
            o.entries.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.let { "${k.removePrefix("num").removePrefix("total")}: ${it.content}" } }
        }
        Loaded(lines, false)
    }
    Column {
        BackBar("$year in review", nav::back)
        val type = (me as? LoadState.Ready)?.value?.type
        if (type == "admin" || type == "root") Row(Modifier.padding(8.dp)) {
            FilterChip(!server, { server = false }, { Text(L("You")) }); Spacer(Modifier.width(8.dp)); FilterChip(server, { server = true }, { Text(L("Server")) })
        }
        Content(state) { lines ->
            Column(Modifier.padding(16.dp), Arrangement.spacedBy(6.dp)) {
                lines.forEach { Text(it, style = MaterialTheme.typography.titleMedium) }
                Button({ shareImage(context, "$year in review", lines, false) }) { Text(L("Share image")) }
                OutlinedButton({ shareImage(context, "$year in review", lines.take(4), true) }) { Text(L("Share short image")) }
            }
        }
    }
}

@Composable
fun AddPodcastScreen(library: Library, nav: Nav) {
    val repo = LocalContext.current.graph.session()?.repo ?: return
    val scope = rememberCoroutineScope()
    var term by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<PodcastSearchResult>>(emptyList()) }
    var selected by remember { mutableStateOf<Pair<String, JsonObject>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var auto by remember { mutableStateOf(false) }
    fun run(block: suspend () -> Unit) { busy = true; scope.launch { try { block() } catch (e: Exception) { message.value = e.message }; busy = false } }
    fun preview(url: String) = run { selected = url to repo.api.podcastFeed(url)["podcast"]!!.jsonObject }

    Column {
        BackBar(tr("ButtonAdd", "Add podcast"), nav::back)
        OutlinedTextField(term, { term = it }, Modifier.fillMaxWidth().padding(12.dp), label = { Text(L("Search or RSS feed URL")) }, singleLine = true, trailingIcon = {
            IconButton({ if (term.startsWith("http")) preview(term.trim()) else run { results = repo.api.searchPodcasts(term) } }) { Icon(Icons.Filled.Search, L("Search")) }
        })
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn { items(results) { r -> Row2(r.title, r.artistName, r.cover ?: "") { r.feedUrl?.let(::preview) } } }
    }
    selected?.let { (url, podcast) ->
        val meta = podcast["metadata"]!!.jsonObject
        fun text(k: String) = (meta[k] as? JsonPrimitive)?.contentOrNull
        val title = text("title") ?: "Podcast"
        AlertDialog({ selected = null }, title = { Text(title) },
            text = {
                Column {
                    Text((text("descriptionPlain") ?: text("description")).orEmpty().take(300))
                    Text("${(podcast["episodes"] as? JsonArray)?.size ?: 0} episodes")
                    Toggle("Auto download new episodes", auto) { auto = it }
                }
            },
            dismissButton = { TextButton({ selected = null }) { Text(tr("ButtonCancel", "Cancel")) } },
            confirmButton = { TextButton({
                selected = null
                run {
                    val lib = org.abs.network.AbsJson.parseToJsonElement(repo.api.getRaw("/api/libraries/${library.id}")).jsonObject
                    val folder = lib["folders"]!!.jsonArray.first().jsonObject
                    val body = buildJsonObject {
                        put("libraryId", library.id); put("folderId", folder["id"]!!)
                        put("path", folder["fullPath"]!!.jsonPrimitive.content + "/" + safeFileName(title))
                        put("autoDownloadEpisodes", auto)
                        putJsonObject("media") {
                            putJsonObject("metadata") { meta.forEach { (k, v) -> put(k, v) }; put("feedUrl", url) }
                            put("autoDownloadEpisodes", auto)
                        }
                    }
                    val created = repo.api.createPodcast(body)
                    refreshSignal.value++
                    nav.go("item/${created.id}")
                }
            }) { Text(tr("ButtonAdd", "Add")) } })
    }
}

@Composable
fun FeedScreen(itemId: String, nav: Nav) {
    val repo = LocalContext.current.graph.session()?.repo ?: return
    val scope = rememberCoroutineScope()
    val state by load(itemId) {
        val item = repo.api.item(itemId)
        val feed = repo.api.podcastFeed(item.media.metadata.feedUrl!!)["podcast"]!!.jsonObject
        val existing = item.media.episodes.map { it.title }.toSet()
        Loaded(feed["episodes"]!!.jsonArray.map { it.jsonObject }.filter { (it["title"] as? JsonPrimitive)?.contentOrNull !in existing }, false)
    }
    val picked = remember { mutableStateListOf<JsonObject>() }
    Column {
        BackBar("Find episodes", nav::back) {
            TextButton({
                scope.launch {
                    try { repo.api.downloadEpisodes(itemId, JsonArray(picked.toList())); message.value = "The server is downloading ${picked.size} episodes"; nav.back() }
                    catch (e: Exception) { message.value = e.message }
                }
            }, enabled = picked.isNotEmpty()) { Text("Download ${picked.size}") }
        }
        Content(state) { episodes ->
            LazyColumn { items(episodes) { e ->
                val on = e in picked
                Row2((e["title"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (e["pubDate"] as? JsonPrimitive)?.contentOrNull,
                    trailing = { Checkbox(on, null) }) { if (on) picked.remove(e) else picked.add(e) }
            } }
        }
    }
}
