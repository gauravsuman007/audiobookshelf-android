package org.abs.app.ui

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.abs.app.downloads.DownloadState
import org.abs.app.graph
import org.abs.model.*
import org.abs.network.AbsJson

@Composable fun progressMap(): Map<String, MediaProgress> {
    val repo = LocalContext.current.graph.session()?.repo ?: return emptyMap()
    return remember(repo) { repo.progressFlow() }.collectAsState(emptyMap()).value
}

/** What was last read, so a page coming back has its rows in the first frame and can shrink into them. */
private var lastDownloads = emptyList<org.abs.app.downloads.DownloadStatus>()

@Composable fun downloads(): List<org.abs.app.downloads.DownloadStatus> {
    val graph = LocalContext.current.graph
    val all by remember { graph.downloads.all }.collectAsState(lastDownloads)
    SideEffect { lastDownloads = all }
    return all
}

@Composable fun downloadedKeys(): Set<String> =
    downloads().let { list -> remember(list) { list.filter { it.state == DownloadState.DONE }.map { it.key }.toSet() } }

/** The pages of a library already fetched, kept while other screens are on top. */
private class Pages {
    val items = mutableStateListOf<LibraryItem>()
    var total by mutableIntStateOf(-1)
    var page by mutableIntStateOf(0)
    var signal = refreshSignal.value
}
private val pages = android.util.LruCache<List<Any?>, Pages>(6)
private val searches = android.util.LruCache<String, SearchResults>(4)

fun entityItem(e: kotlinx.serialization.json.JsonElement): LibraryItem? = runCatching { AbsJson.decodeFromJsonElement(LibraryItem.serializer(), e) }.getOrNull()

@Composable
fun HomeScreen(library: Library, nav: Nav) {
    val context = LocalContext.current
    val graph = context.graph
    val repo = graph.session()?.repo ?: return
    val state by load(repo.scope, library.id) { repo.shelves(library.id) }
    val progress = progressMap()
    val downloaded = downloadedKeys()
    val settings by graph.settings.flow.collectAsState()
    val local = downloads()
    val scope = rememberCoroutineScope()
    var removing by remember { mutableStateOf<LibraryItem?>(null) }
    val year = java.time.LocalDate.now().let { if (it.monthValue == 12) it.year else it.year - 1 }
    val month = java.time.LocalDate.now().monthValue

    Content(state) { shelves ->
        LazyColumn(Modifier.fillMaxSize()) {
            if ((month == 12 || month == 1) && !settings.hideYearBanner) item {
                Card(Modifier.fillMaxWidth().padding(12.dp)) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ nav.go("year/$year") }, Modifier.weight(1f)) { Text("$year Year in Review") }
                        IconButton({ graph.settings.update { it.copy(hideYearBanner = true) } }) { Icon(Icons.Filled.Close, tr("ButtonClose", "Close")) }
                    }
                }
            }
            val localHere = local.filter { it.state == DownloadState.DONE && it.job.item.libraryId == library.id }
            val filled = shelves.filter { it.entities.isNotEmpty() }
            // Downloads come straight after what is being listened to.
            val split = filled.indexOfLast { it.id.startsWith("continue-") && it.id != "continue-series" } + 1

            fun shelfRows(list: List<Shelf>) = items(list, key = { it.id }) { shelf ->
                ShelfTitle(shelf.label)
                // Covers keep their own height and stand on a common line.
                LazyRow(verticalAlignment = Alignment.Bottom) {
                    items(shelf.entities) { entity ->
                        val width = Modifier.width(cardWidth())
                        when (shelf.type) {
                            "book", "podcast", "episode" -> entityItem(entity)?.let { item ->
                                val key = progressKey(item.id, item.recentEpisode?.id)
                                BookCard(item, progress[key], key in downloaded, width,
                                    onLongClick = if (shelf.id == "continue-listening" || shelf.id == "continue-reading") ({ removing = item }) else null, natural = true) {
                                    nav.go(item.recentEpisode?.let { "episode/${item.id}/${it.id}" } ?: "item/${item.id}")
                                }
                            }
                            else -> {
                                val o = entity.jsonObject
                                val id = o["id"]?.jsonPrimitive?.content.orEmpty()
                                val name = o["name"]?.jsonPrimitive?.content.orEmpty()
                                val zoom = zoomSource()
                                Column(width.combined({ zoom.tap(); nav.go(if (shelf.type == "series") "series/$id" else "author/$id") }).padding(6.dp)) {
                                    val api = graph.session()?.api
                                    val first = (o["books"] as? kotlinx.serialization.json.JsonArray)?.firstOrNull()?.jsonObject?.get("id")?.jsonPrimitive?.content
                                    Cover(if (shelf.type == "series") first?.let { api?.coverUrl(it) } else api?.authorImageUrl(id), name, zoom.modifier.fillMaxWidth().aspectRatio(1f))
                                    Text(name, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
            shelfRows(filled.take(split))
            if (localHere.isNotEmpty()) item(key = "downloaded") {
                ShelfTitle(if (library.mediaType == "podcast") tr("LabelLocalPodcasts", "Local Podcasts") else tr("LabelLocalBooks", "Local Books"))
                LazyRow(verticalAlignment = Alignment.Bottom) { items(localHere, key = { it.key }) { d -> DownloadedCard(d, progress[d.key].takeIf { d.scope == repo.scope }, nav) } }
            }
            shelfRows(filled.drop(split))
        }
        if (shelves.all { it.entities.isEmpty() }) Empty(tr("MessageBookshelfEmpty", "Nothing here yet"))
    }
    removing?.let { item ->
        Confirm(tr("LabelContinueListening", "Continue Listening"), item.title, tr("ButtonRemove", "Remove"), { removing = null }) {
            scope.launch {
                runCatching {
                    progress[progressKey(item.id, item.recentEpisode?.id)]?.id?.let { repo.api.removeFromContinueListening(it) }
                    refreshSignal.value++
                }
            }
        }
    }
}

@Composable
private fun ShelfTitle(text: String) = Text(text, Modifier.padding(start = 16.dp, top = 20.dp, bottom = 6.dp), style = MaterialTheme.typography.titleLarge,
    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)

/** A downloaded book on the home shelf, with how far it has been listened to. */
@Composable
private fun DownloadedCard(d: org.abs.app.downloads.DownloadStatus, progress: MediaProgress?, nav: Nav) {
    val zoom = zoomSource()
    val item = d.job.item
    Column(Modifier.width(cardWidth()).combined({ zoom.tap(); nav.go("local/${nav.enc(d.scope)}/${nav.enc(d.key)}") }).padding(6.dp)) {
        ArtCover(item.coverPath?.let { java.io.File(it) }, item.title, Modifier.fillMaxWidth(), zoom.modifier) {
            if (progress != null && (progress.progress > 0 || progress.isFinished))
                CoverProgress(if (progress.isFinished) 1f else progress.progress.toFloat(), Modifier.align(Alignment.BottomStart))
        }
        Text(item.title, Modifier.padding(top = 6.dp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
        Text(progressText(progress) ?: item.author, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** "43% · 2 hr left", or nothing for a book not started. */
fun progressText(p: MediaProgress?): String? = when {
    p == null || !p.isFinished && p.progress <= 0 -> null
    p.isFinished -> L("Finished")
    p.duration > 0 -> "${(p.progress * 100).toInt()}% · ${formatLength(p.duration - p.currentTime)} left"
    else -> "${(p.progress * 100).toInt()}%"
}

data class SortOption(val value: String, val key: String, val label: String)

fun sortOptions(mediaType: String): List<SortOption> = buildList {
    add(SortOption("media.metadata.title", "LabelTitle", "Title"))
    if (mediaType == "podcast") {
        add(SortOption("media.metadata.author", "LabelAuthor", "Author"))
        add(SortOption("media.numTracks", "LabelNumberOfEpisodes", "# of episodes"))
    } else {
        add(SortOption("media.metadata.authorName", "LabelAuthorFirstLast", "Author (first last)"))
        add(SortOption("media.metadata.authorNameLF", "LabelAuthorLastFirst", "Author (last, first)"))
        add(SortOption("media.metadata.publishedYear", "LabelPublishYear", "Publish year"))
        add(SortOption("media.duration", "LabelDuration", "Duration"))
        add(SortOption("progress", "LabelLibrarySortByProgress", "Progress: last updated"))
        add(SortOption("progress.createdAt", "LabelLibrarySortByProgressStarted", "Progress: started"))
        add(SortOption("progress.finishedAt", "LabelLibrarySortByProgressFinished", "Progress: finished"))
    }
    add(SortOption("addedAt", "LabelAddedAt", "Added at"))
    add(SortOption("size", "LabelSize", "Size"))
    add(SortOption("birthtimeMs", "LabelFileBirthtime", "File birthtime"))
    add(SortOption("mtimeMs", "LabelFileModified", "File modified"))
    add(SortOption("random", "LabelRandomly", "Randomly"))
}

/** label -> encoded filter value, for every filter group the server offers. */
fun filterGroups(data: FilterData, mediaType: String): Map<String, List<Pair<String, String>>> {
    fun plain(group: String, values: List<String>) = values.map { it to encodeFilter(group, it) }
    val groups = linkedMapOf<String, List<Pair<String, String>>>()
    if (mediaType == "book") groups["Progress"] = listOf("Finished" to "finished", "In progress" to "in-progress", "Not started" to "not-started", "Not finished" to "not-finished")
        .map { it.first to encodeFilter("progress", it.second) }
    groups["Genre"] = plain("genres", data.genres)
    groups["Tag"] = plain("tags", data.tags)
    if (mediaType == "book") {
        groups["Series"] = listOf("No series" to encodeFilter("series", "no-series")) + data.series.map { it.name to encodeFilter("series", it.id) }
        groups["Author"] = data.authors.map { it.name to encodeFilter("authors", it.id) }
        groups["Narrator"] = plain("narrators", data.narrators)
        groups["Publisher"] = plain("publishers", data.publishers)
        groups["Ebooks"] = listOf("Has ebook" to encodeFilter("ebooks", "ebook"), "Has supplementary ebook" to encodeFilter("ebooks", "supplementary"))
    }
    groups["Language"] = plain("languages", data.languages)
    groups["Other"] = listOf("Explicit" to encodeFilter("explicit", "explicit"), "Abridged" to encodeFilter("abridged", "abridged"),
        "RSS feed open" to encodeFilter("feed-open", "feed-open"), "Issues" to "issues")
    return groups.filterValues { it.isNotEmpty() }
}

/** Section letter (or year) for the fast scroller. */
fun jumpLabel(item: LibraryItem, sort: String): String? = when (sort) {
    "media.metadata.title" -> item.title
    "media.metadata.authorName", "media.metadata.author" -> item.author
    "media.metadata.authorNameLF" -> item.author.substringAfterLast(' ')
    "media.metadata.publishedYear" -> return item.media.metadata.publishedYear
    else -> null
}?.trim()?.firstOrNull()?.uppercaseChar()?.toString()

@Composable
fun LibraryScreen(library: Library, nav: Nav) {
    val graph = LocalContext.current.graph
    val repo = graph.session()?.repo ?: return
    val settings by graph.settings.flow.collectAsState()
    val prefs = LocalContext.current.getSharedPreferences("library-view", 0)
    val key = "${repo.scope}:${library.id}"
    var sort by remember(key) { mutableStateOf(prefs.getString("$key:sort", "media.metadata.title")!!) }
    var desc by remember(key) { mutableStateOf(prefs.getBoolean("$key:desc", false)) }
    var filter by remember(key) { mutableStateOf(prefs.getString("$key:filter", null)) }
    var collapse by remember(key) { mutableStateOf(prefs.getBoolean("$key:collapse", false)) }
    val kept = remember(key, sort, desc, filter, collapse) {
        val id = listOf(key, sort, desc, filter, collapse)
        pages[id] ?: Pages().also { pages.put(id, it) }
    }
    val items = kept.items
    var error by remember(key, sort, desc, filter, collapse) { mutableStateOf<String?>(null) }
    var stale by remember(key) { mutableStateOf(false) }
    var showSort by remember { mutableStateOf(false) }
    var showFilter by remember { mutableStateOf(false) }
    val signal by refreshSignal.collectAsState()
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val progress = progressMap()
    val downloaded = downloadedKeys()

    var selection by remember(key) { mutableStateOf(emptySet<String>()) }
    var addToList by remember { mutableStateOf(false) }
    val task = org.abs.app.ui.web.rememberTask()
    val access = org.abs.app.ui.web.access()
    androidx.activity.compose.BackHandler(selection.isNotEmpty()) { selection = emptySet() }
    fun select(id: String) { selection = if (id in selection) selection - id else selection + id }
    fun save() = prefs.edit().putString("$key:sort", sort).putBoolean("$key:desc", desc).putString("$key:filter", filter).putBoolean("$key:collapse", collapse).apply()

    // Load the next page as the end of the list comes into view.
    val nearEnd by remember(items) { derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= items.size - 18 } }
    LaunchedEffect(kept, signal) {
        // Something changed since these pages were read: fetch them again and swap them in at once.
        if (kept.signal == signal || kept.page == 0) { kept.signal = signal; return@LaunchedEffect }
        runCatching {
            (0 until kept.page).map { repo.items(library.id, it, sort, desc, filter, collapse).value }
        }.onSuccess { fresh ->
            val next = fresh.flatMap { it.results }.distinctBy { it.id }
            items.clear(); items.addAll(next)
            kept.total = fresh.last().total
            kept.signal = signal
        }
    }
    LaunchedEffect(kept, nearEnd, kept.page) {
        if (!nearEnd || (kept.total >= 0 && items.size >= kept.total)) return@LaunchedEffect
        try {
            val result = repo.items(library.id, kept.page, sort, desc, filter, collapse)
            items.addAll(result.value.results.filter { new -> items.none { it.id == new.id } })
            stale = result.stale
            kept.total = if (result.value.results.isEmpty()) items.size else result.value.total
            kept.page++
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = e.message }
    }

    val total = kept.total
    Column(Modifier.fillMaxSize()) {
        if (selection.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ selection = emptySet() }) { Icon(Icons.Filled.Close, L("Stop selecting")) }
            Text("${selection.size} selected", Modifier.weight(1f), maxLines = 1)
            org.abs.app.ui.web.Menu(buildList<Pair<String, () -> Unit>> {
                fun mark(finished: Boolean) { val ids = selection; selection = emptySet(); task("Updated ${ids.size} items") { ids.forEach { repo.setFinished(it, null, finished) } } }
                add("Mark finished" to { mark(true) })
                add("Mark not finished" to { mark(false) })
                if (library.mediaType == "book") add("Add to collection or playlist" to { addToList = true })
                if (access.download) add("Download" to {
                    val ids = selection; selection = emptySet()
                    scope.launch { withCellularCheck(graph, true) { ids.forEach { graph.downloads.enqueue(repo.scope, repo.item(it).value, null, null, graph.settings.value.downloadCellular == CellularPolicy.ALWAYS) } } }
                })
                if (access.update || access.delete) add("Edit, match or delete" to { nav.go("batch/${selection.joinToString(",")}"); selection = emptySet() })
                add("Select all loaded" to { selection = items.map { it.id }.toSet() })
            })
        } else Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (total >= 0) "$total" else "…", Modifier.weight(1f))
            if (stale) Text(tr("MessageOffline", "Offline"))
            if (library.mediaType == "book") {
                IconToggleButton(collapse, { collapse = it; save() }) { Icon(Icons.Filled.Layers, tr("LabelCollapseSeries", "Collapse series")) }
                IconToggleButton(settings.showSubtitles, { v -> graph.settings.update { it.copy(showSubtitles = v) } }) { Icon(Icons.Filled.Subtitles, L("Show subtitles")) }
            }
            IconButton({ showFilter = true }) { Icon(if (filter == null) Icons.Filled.FilterList else Icons.Filled.FilterAlt, tr("LabelFilter", "Filter")) }
            IconButton({ showSort = true }) { Icon(Icons.Filled.Sort, tr("LabelSort", "Sort")) }
            IconButton({ graph.settings.update { it.copy(listView = !it.listView) } }) {
                Icon(if (settings.listView) Icons.Filled.GridView else Icons.Filled.ViewList, tr("LabelToggleView", "Toggle view"))
            }
        }
        Box(Modifier.fillMaxSize()) {
            LazyVerticalGrid(if (settings.listView) GridCells.Fixed(1) else GridCells.Adaptive(cardWidth() - 14.dp), state = grid, modifier = Modifier.fillMaxSize()) {
                items(items, key = { it.id }) { item ->
                    val open = { if (selection.isNotEmpty()) select(item.id) else nav.go("item/${item.id}") }
                    if (settings.listView) Row2((if (item.id in selection) "✓ " else "") + item.title, listOfNotNull(item.media.metadata.subtitle?.takeIf { settings.showSubtitles }, item.author, formatClock((item.media.duration * 1000).toLong()).takeIf { item.media.duration > 0 },
                        progress[item.id]?.let { if (it.isFinished) "✓" else "${(it.progress * 100).toInt()}%" }, "⤓".takeIf { item.id in downloaded }).joinToString(" · "),
                        cover = coverUrl(item.id) ?: "", onLongClick = { select(item.id) }, onClick = open)
                    else Column(if (item.id in selection) Modifier.background(MaterialTheme.colorScheme.primaryContainer) else Modifier) {
                        BookCard(item, progress[item.id], item.id in downloaded, onLongClick = { select(item.id) }, onClick = open)
                        item.media.metadata.subtitle?.takeIf { settings.showSubtitles }?.let { Text(it, Modifier.padding(horizontal = 6.dp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            val labels = remember(items.size, sort) { items.mapIndexedNotNull { i, it -> jumpLabel(it, sort)?.let { l -> l to i } }.distinctBy { it.first } }
            if (labels.size > 3) Column(Modifier.align(Alignment.CenterEnd)) {
                labels.take(30).forEach { (label, index) ->
                    Text(label, Modifier.combined({ scope.launch { grid.scrollToItem(index) } }).padding(horizontal = 6.dp), style = MaterialTheme.typography.labelSmall)
                }
            }
            if (total == 0) Empty(tr("MessageNoItems", "No items"))
            if (total < 0 && error != null) Empty(error!!) else if (total < 0) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
    }

    if (addToList) org.abs.app.ui.web.AddToList(selection.toList()) { addToList = false; selection = emptySet() }
    if (showSort) AlertDialog({ showSort = false }, confirmButton = { TextButton({ showSort = false }) { Text(tr("ButtonClose", "Close")) } }, text = {
        LazyColumn {
            items(sortOptions(library.mediaType)) { o ->
                Row2(tr(o.key, o.label), trailing = { if (sort == o.value) Text(if (desc) "↓" else "↑") }) {
                    if (sort == o.value) desc = !desc else { sort = o.value; desc = false }
                    save(); showSort = false
                }
            }
        }
    })
    if (showFilter) {
        val data by load(library.id) { repo.filterData(library.id) }
        var group by remember { mutableStateOf<String?>(null) }
        AlertDialog({ showFilter = false }, confirmButton = { TextButton({ showFilter = false }) { Text(tr("ButtonClose", "Close")) } }, text = {
            Box(Modifier.height(420.dp)) {
                Content(data) { d ->
                    val groups = filterGroups(d, library.mediaType)
                    LazyColumn {
                        item {
                            if (group == null) Row2(tr("LabelAll", "All")) { filter = null; save(); showFilter = false }
                            else Row2("← $group") { group = null }
                        }
                        if (group == null) items(groups.keys.toList()) { g -> Row2(g) { group = g } }
                        else items(groups[group].orEmpty()) { (label, value) ->
                            Row2(label, trailing = { if (filter == value) Text("✓") }) { filter = value; save(); showFilter = false }
                        }
                    }
                }
            }
        })
    }
}

@Composable
fun SeriesListScreen(library: Library, nav: Nav) {
    val repo = LocalContext.current.graph.session()?.repo ?: return
    val state by load(library.id) { repo.series(library.id) }
    val progress = progressMap()
    Content(state) { page ->
        if (page.results.isEmpty()) Empty(tr("MessageNoSeries", "No series"))
        else {
        var order by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("name") }
        org.abs.app.ui.web.Choice("Sort", order, listOf("name" to "Name", "count" to "Number of books", "added" to "Last book added", "updated" to "Last book updated", "duration" to "Total duration")) { order = it }
        val sorted = remember(page, order) {
            when (order) {
                "count" -> page.results.sortedByDescending { it.books.size }
                "added" -> page.results.sortedByDescending { s -> s.books.maxOfOrNull { it.addedAt } }
                "updated" -> page.results.sortedByDescending { s -> s.books.maxOfOrNull { it.updatedAt } }
                "duration" -> page.results.sortedByDescending { s -> s.books.sumOf { it.media.duration } }
                else -> page.results
            }
        }
        // One wide card per series with its covers fanned out, as in the official app.
        LazyVerticalGrid(GridCells.Adaptive(300.dp), Modifier.fillMaxSize()) { items(sorted, key = { it.id }) { s ->
            val zoom = zoomSource()
            Column(Modifier.combined({ zoom.tap(); nav.go("series/${s.id}") }).padding(horizontal = 16.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(zoom.modifier) { CoverFan(s.books.take(10).map { coverUrl(it.id) }, s.name) }
                Text(s.name, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${s.books.size} ${if (s.books.size == 1) "book" else "books"} · ${s.books.count { progress[it.id]?.isFinished == true }} finished", style = MaterialTheme.typography.bodySmall)
            }
        } }
        }
    }
}

@Composable
private fun CoverFan(covers: List<String?>, name: String) {
    BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(2f * coverShape.coerceAtLeast(0.8f)).clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp))) {
        val one = minOf(maxHeight * coverShape, maxWidth)
        val step = if (covers.size > 1) (maxWidth - one) / (covers.size - 1) else 0.dp
        // Later books go underneath, so the first one is whole.
        covers.indices.reversed().forEach { i ->
            Cover(covers[i], if (i == 0) name else "", Modifier.offset(x = if (covers.size > 1) step * i else (maxWidth - one) / 2).width(one).fillMaxHeight())
        }
    }
}

@Composable
fun ItemGrid(items: List<LibraryItem>, nav: Nav, header: @Composable () -> Unit = {}) {
    val progress = progressMap()
    val downloaded = downloadedKeys()
    LazyVerticalGrid(GridCells.Adaptive(cardWidth() - 14.dp), Modifier.fillMaxSize()) {
        item(span = { GridItemSpan(maxLineSpan) }) { header() }
        items(items, key = { it.id }) { BookCard(it, progress[it.id], it.id in downloaded) { nav.go("item/${it.id}") } }
    }
}

@Composable
fun SeriesScreen(library: Library, seriesId: String, nav: Nav) {
    val repo = LocalContext.current.graph.session()?.repo ?: return
    val state by load(seriesId) {
        val all = repo.series(library.id)
        org.abs.app.data.Loaded(all.value.results.first { it.id == seriesId }, all.stale)
    }
    val progress = progressMap()
    Column {
        val series = (state as? LoadState.Ready)?.value
        val task = org.abs.app.ui.web.rememberTask()
        val access = org.abs.app.ui.web.access()
        BackBar(series?.name ?: "", nav::back) {
            if (series != null) {
                fun mark(finished: Boolean) = task(if (finished) "Marked finished" else "Marked not finished") { series.books.forEach { repo.setFinished(it.id, null, finished) } }
                org.abs.app.ui.web.Menu(buildList<Pair<String, () -> Unit>> {
                    add("Mark series finished" to { mark(true); Unit })
                    add("Mark series not finished" to { mark(false); Unit })
                    add("Remove from Continue Series" to { task("Removed") { repo.api.call("GET", "/api/me/series/$seriesId/remove-from-continue-listening") }; Unit })
                    add("Add back to Continue Series" to { task("Added back") { repo.api.call("GET", "/api/me/series/$seriesId/readd-to-continue-listening") }; Unit })
                    if (access.update) add("Edit series" to { nav.go("series-edit/$seriesId") })
                })
            }
        }
        Content(state) { s ->
            ItemGrid(s.books, nav) {
                Text("${s.books.count { progress[it.id]?.isFinished == true }} / ${s.books.size} ${tr("LabelFinished", "finished")}", Modifier.padding(12.dp))
            }
        }
    }
}

@Composable
fun AuthorsScreen(library: Library, nav: Nav) {
    val repo = LocalContext.current.graph.session()?.repo ?: return
    val state by load(library.id) { repo.authors(library.id) }
    Content(state) { authors ->
        var order by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("name") }
        org.abs.app.ui.web.Choice("Sort", order, listOf("name" to "Name", "last" to "Last name", "count" to "Number of books")) { order = it }
        @Suppress("NAME_SHADOWING") val authors = remember(authors, order) {
            when (order) { "count" -> authors.sortedByDescending { it.numBooks }; "last" -> authors.sortedBy { it.name.substringAfterLast(' ').lowercase() }; else -> authors }
        }
        LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize()) {
            items(authors, key = { it.id }) { a ->
                val zoom = zoomSource()
                Box(Modifier.combined({ zoom.tap(); nav.go("author/${a.id}") }).padding(8.dp)) {
                    Cover(repo.api.authorImageUrl(a.id), a.name, zoom.modifier.fillMaxWidth().aspectRatio(0.8f), crop = true)
                    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xB3000000)).padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(a.name, color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${a.numBooks} ${if (a.numBooks == 1) "book" else "books"}", color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
fun AuthorScreen(id: String, nav: Nav) {
    val repo = LocalContext.current.graph.session()?.repo ?: return
    val state by load(id) { repo.author(id) }
    Column {
        val access = org.abs.app.ui.web.access()
        BackBar((state as? LoadState.Ready)?.value?.name ?: "", nav::back) {
            if (access.update) IconButton({ nav.go("author-edit/$id") }) { Icon(Icons.Filled.Edit, L("Edit author")) }
        }
        Content(state) { a -> ItemGrid(a.libraryItems, nav) { a.description?.let { Text(it, Modifier.padding(12.dp)) } } }
    }
}

@Composable
fun CollectionsScreen(library: Library, nav: Nav, playlists: Boolean) {
    val repo = LocalContext.current.graph.session()?.repo ?: return
    val state by load(library.id, playlists) {
        if (playlists) repo.playlists(library.id).let { l -> org.abs.app.data.Loaded(l.value.map { Triple(it.id, it.name, it.items.map { e -> e.libraryItemId }) }, l.stale) }
        else repo.collections(library.id).let { l -> org.abs.app.data.Loaded(l.value.map { Triple(it.id, it.name, it.books.map { b -> b.id }) }, l.stale) }
    }
    Content(state) { list ->
        if (list.isEmpty()) Empty(if (playlists) tr("MessageNoUserPlaylists", "No playlists") else tr("MessageNoCollections", "No collections"))
        else LazyColumn { items(list, key = { it.first }) { (id, name, ids) ->
            Row2(name, "${ids.size}", ids.firstOrNull()?.let { coverUrl(it) } ?: "") { nav.go("${if (playlists) "playlist" else "collection"}/$id") }
        } }
    }
}

private data class Entry(val itemId: String, val episodeId: String?, val title: String, val subtitle: String, val audio: Boolean)

@Composable
fun CollectionScreen(id: String, nav: Nav, playlist: Boolean) {
    val graph = LocalContext.current.graph
    val repo = graph.session()?.repo ?: return
    val scope = rememberCoroutineScope()
    val state by load(id, playlist) {
        org.abs.app.data.Loaded(
            if (playlist) repo.api.playlist(id).let { p ->
                p.name to p.items.map { e -> Entry(e.libraryItemId, e.episodeId, e.episode?.title ?: e.libraryItem?.title.orEmpty(), e.libraryItem?.author.orEmpty(), true) }
            } else repo.api.collection(id).let { c -> c.name to c.books.map { Entry(it.id, null, it.title, it.author, it.hasAudio) } },
            false,
        )
    }
    val progress = progressMap()
    Column {
        BackBar((state as? LoadState.Ready)?.value?.first ?: "", nav::back) {
            IconButton({ nav.go("${if (playlist) "playlist" else "collection"}-edit/$id") }) { Icon(Icons.Filled.Edit, L("Edit")) }
        }
        Content(state) { (_, entries) ->
            Button({
                val playable = entries.filter { it.audio && progress[progressKey(it.itemId, it.episodeId)]?.isFinished != true }.ifEmpty { entries.filter { it.audio } }
                scope.launch { startPlayback(nav, graph) { graph.player.playQueue(playable.map { it.itemId to it.episodeId }) } }
            }, Modifier.padding(12.dp)) { Text(tr("ButtonPlayAll", "Play all")) }
            LazyColumn { items(entries) { e ->
                Row2(e.title, e.subtitle, coverUrl(e.itemId) ?: "", trailing = {
                    Row {
                        if (progress[progressKey(e.itemId, e.episodeId)]?.isFinished == true) Text("✓")
                        if (playlist) IconButton({ scope.launch { runCatching { repo.api.removeFromPlaylist(id, e.itemId, e.episodeId) }; refreshSignal.value++; } }) {
                            Icon(Icons.Filled.Close, tr("ButtonRemove", "Remove"))
                        }
                    }
                }) { nav.go(e.episodeId?.let { "episode/${e.itemId}/$it" } ?: "item/${e.itemId}") }
            } }
        }
    }
}

@Composable
fun LatestScreen(library: Library, nav: Nav) {
    val graph = LocalContext.current.graph
    val repo = graph.session()?.repo ?: return
    val scope = rememberCoroutineScope()
    val state by load(library.id) { repo.recentEpisodes(library.id) }
    val progress = progressMap()
    Content(state) { recent ->
        LazyColumn { items(recent.episodes, key = { it.id }) { e ->
            Row2(e.title, e.podcast?.metadata?.title, coverUrl(e.libraryItemId) ?: "", trailing = {
                IconButton({ scope.launch { startPlayback(nav, graph) { graph.player.play(e.libraryItemId, e.id) } } }) {
                    Icon(if (progress[progressKey(e.libraryItemId, e.id)]?.isFinished == true) Icons.Filled.Check else Icons.Filled.PlayArrow, tr("ButtonPlay", "Play"))
                }
            }) { nav.go("episode/${e.libraryItemId}/${e.id}") }
        } }
    }
}

@Composable
fun SearchScreen(library: Library, nav: Nav) {
    val repo = LocalContext.current.graph.session()?.repo ?: return
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf(searches["${library.id}:$query"]) }
    LaunchedEffect(query) {
        if (query.length < 2) { results = null; return@LaunchedEffect }
        if (results == null || results != searches["${library.id}:$query"]) kotlinx.coroutines.delay(350)
        results = runCatching { repo.search(library.id, query).also { searches.put("${library.id}:$query", it) } }.getOrDefault(results ?: SearchResults())
    }
    Column {
        BackBar(tr("ButtonSearch", "Search"), nav::back)
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(12.dp), singleLine = true, label = { Text(tr("PlaceholderSearch", "Search")) })
        val r = results ?: return@Column
        LazyColumn {
            fun header(title: String, show: Boolean) { if (show) item { Text(L(title), Modifier.padding(12.dp), style = MaterialTheme.typography.titleMedium) } }
            header("Books", r.book.isNotEmpty())
            items(r.book) { Row2(it.libraryItem.title, it.libraryItem.author, coverUrl(it.libraryItem.id) ?: "") { nav.go("item/${it.libraryItem.id}") } }
            header("Podcasts", r.podcast.isNotEmpty())
            items(r.podcast) { Row2(it.libraryItem.title, it.libraryItem.author, coverUrl(it.libraryItem.id) ?: "") { nav.go("item/${it.libraryItem.id}") } }
            header("Episodes", r.episodes.isNotEmpty())
            items(r.episodes) { e -> Row2(e.libraryItem.recentEpisode?.title ?: e.libraryItem.title, e.libraryItem.title, coverUrl(e.libraryItem.id) ?: "") {
                nav.go(e.libraryItem.recentEpisode?.let { "episode/${e.libraryItem.id}/${it.id}" } ?: "item/${e.libraryItem.id}")
            } }
            header("Series", r.series.isNotEmpty())
            items(r.series) { Row2(it.series.name, "${it.books.size}") { nav.go("series/${it.series.id}") } }
            header("Authors", r.authors.isNotEmpty())
            items(r.authors) { Row2(it.name, "${it.numBooks}") { nav.go("author/${it.id}") } }
            header("Narrators", r.narrators.isNotEmpty())
            items(r.narrators) { n -> Row2(n.name, "${n.numBooks}") { nav.go("filtered/${nav.enc(encodeFilter("narrators", n.name))}/${nav.enc(n.name)}") } }
            header("Tags", r.tags.isNotEmpty())
            items(r.tags) { t -> Row2(t.name, "${t.numItems}") { nav.go("filtered/${nav.enc(encodeFilter("tags", t.name))}/${nav.enc(t.name)}") } }
        }
    }
}

@Composable
fun FilteredScreen(library: Library, filter: String, title: String, nav: Nav) {
    val repo = LocalContext.current.graph.session()?.repo ?: return
    val state by load(library.id, filter) {
        val l = repo.items(library.id, 0, "media.metadata.title", false, filter, false)
        org.abs.app.data.Loaded(l.value.results, l.stale)
    }
    Column { BackBar(title, nav::back); Content(state) { ItemGrid(it, nav) } }
}
