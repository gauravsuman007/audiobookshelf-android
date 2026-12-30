package org.abs.app.ui.web

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.serialization.json.*
import org.abs.app.graph
import org.abs.app.ui.*
import org.abs.model.*
import org.abs.network.UploadPart

fun uploadPart(context: Context, uri: Uri, field: String, fallback: String = "file"): UploadPart {
    var name = fallback
    var size = -1L
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
        if (it.moveToFirst()) { name = it.getString(0) ?: fallback; if (!it.isNull(1)) size = it.getLong(1) }
    }
    return UploadPart(field, name, size) { context.contentResolver.openInputStream(uri) ?: error("Cannot open $name") }
}

private fun detailFields(podcast: Boolean) = if (podcast) listOf(
    Field("metadata.title", "Title", wide = true), Field("metadata.author", "Author", source = "authors"), Field("metadata.language", "Language", source = "languages"),
    Field("metadata.genres", "Genres", Kind.LIST, source = "genres"), Field("tags", "Tags", Kind.LIST, source = "tags"),
    Field("metadata.description", "Description", Kind.LONG),
    Field("metadata.feedUrl", "Feed URL", wide = true), Field("metadata.itunesId", "iTunes ID"), Field("metadata.releaseDate", "Release date"),
    Field("metadata.type", "Type", Kind.CHOICE, listOf("episodic" to "Episodic", "serial" to "Serial")),
    Field("metadata.explicit", "Explicit", Kind.BOOL), Field("autoDownloadEpisodes", "Auto-download new episodes", Kind.BOOL),
) else listOf(
    Field("metadata.title", "Title", wide = true), Field("metadata.subtitle", "Subtitle", wide = true),
    Field("metadata.authors", "Authors", Kind.NAMES, source = "authors"), Field("metadata.narrators", "Narrators", Kind.LIST, source = "narrators"),
    Field("metadata.series", "Series", Kind.SERIES),
    Field("metadata.genres", "Genres", Kind.LIST, source = "genres"), Field("tags", "Tags", Kind.LIST, source = "tags"),
    Field("metadata.publisher", "Publisher", source = "publishers"), Field("metadata.publishedYear", "Publish year"),
    Field("metadata.language", "Language", source = "languages"), Field("metadata.isbn", "ISBN"), Field("metadata.asin", "ASIN"),
    Field("metadata.description", "Description", Kind.LONG),
    Field("metadata.explicit", "Explicit", Kind.BOOL), Field("metadata.abridged", "Abridged", Kind.BOOL),
)

private fun isPodcast(item: JsonElement) = item.text("mediaType") == "podcast"
private suspend fun providers(api: org.abs.network.AbsApi, key: String) = api.call("GET", "/api/search/providers").objects("providers.$key").map { it.text("value") to it.text("text") }

@Composable
private fun providerChoice(key: String, value: String, onPick: (String) -> Unit) {
    val api = api() ?: return
    var options by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    LaunchedEffect(key) { options = runCatching { providers(api, key) }.getOrDefault(emptyList()) }
    Choice("Provider", value, options, onPick)
}

/** A page about one item, with tabs to move between the ways of editing it. */
@Composable
private fun ItemPage(id: String, title: String, nav: Nav, tab: String? = null, body: @Composable ColumnScope.(JsonElement) -> Unit) {
    val access = access()
    var podcast by remember { mutableStateOf<Boolean?>(null) }
    Page(title, nav, top = {
        val kind = podcast
        if (tab != null && access.update && kind != null) EditTabs(id, tab, kind, nav)
    }) {
        Remote("/api/items/$id?expanded=1") { item ->
            LaunchedEffect(item) { podcast = isPodcast(item) }
            Suggestions(item.text("libraryId")) { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { body(item) } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditTabs(id: String, current: String, podcast: Boolean, nav: Nav) {
    val tabs = listOfNotNull("edit" to "Details", "cover" to "Cover", "match" to "Match", if (podcast) null else "chapters" to "Chapters", "files" to "Files")
    val page = LocalPage.current
    var next by remember { mutableStateOf<String?>(null) }
    val selected = tabs.indexOfFirst { it.first == current }.coerceAtLeast(0)
    PrimaryScrollableTabRow(selected, edgePadding = 8.dp) {
        tabs.forEachIndexed { i, (route, label) ->
            Tab(i == selected, { if (route != current) { if (page?.dirty == true) next = route else nav.swap("$route/$id") } }, text = { Text(L(label)) })
        }
    }
    next?.let { route -> Confirm("Discard changes?", "Your edits have not been saved.", "Discard", { next = null }) { nav.swap("$route/$id") } }
}

@Composable
fun EditDetails(id: String, nav: Nav) {
    val api = api() ?: return
    ItemPage(id, "Edit details", nav, "edit") { item ->
        val media = item.at("media") as JsonObject
        val initial = obj("metadata" to media["metadata"], "tags" to media["tags"], "autoDownloadEpisodes" to media["autoDownloadEpisodes"])
        SaveForm(initial, detailFields(isPodcast(item)), pinned = true) { changed, _ -> api.call("PATCH", "/api/items/$id/media", changed) }
    }
}

@Composable
fun EditCover(id: String, nav: Nav) {
    val api = api() ?: return
    val context = LocalContext.current
    val task = rememberTask()
    var url by remember { mutableStateOf("") }
    var provider by remember { mutableStateOf("best") }
    var results by remember { mutableStateOf(emptyList<String>()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) task("Cover updated") { api.upload("/api/items/$id/cover", emptyMap(), listOf(uploadPart(context, uri, "cover", "cover.jpg"))) }
    }
    ItemPage(id, "Cover", nav, "cover") { item ->
        val revision by refreshSignal.collectAsState()
        Cover(api.coverUrl(id) + "&ts=$revision", item.text("media.metadata.title"), Modifier.size(220.dp).align(androidx.compose.ui.Alignment.CenterHorizontally))
        Buttons {
            Button({ picker.launch("image/*") }) { Text(L("Upload from device")) }
            Danger("Remove cover") { task("Cover removed") { api.call("DELETE", "/api/items/$id/cover") } }
        }
        Input("Image URL", url, { url = it })
        Button({ task("Cover updated") { api.call("POST", "/api/items/$id/cover", obj("url" to url.trim())) } }, enabled = url.isNotBlank()) { Text(L("Use URL")) }
        Header("Search for covers")
        providerChoice("booksCovers", provider) { provider = it }
        Button({
            task {
                val q = "title=${api.query(item.text("media.metadata.title"))}&author=${api.query(item.text("media.metadata.authorName"))}&provider=${api.query(provider)}" +
                    if (isPodcast(item)) "&podcast=1" else ""
                results = api.call("GET", "/api/search/covers?$q").strings("results")
            }
        }) { Text(L("Search")) }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = (maxWidth / 160.dp).toInt().coerceIn(2, 4)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                results.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                        row.forEach { cover ->
                            Cover(cover, "Result", Modifier.weight(1f).aspectRatio(1f).combined({ task("Cover updated") { api.call("POST", "/api/items/$id/cover", obj("url" to cover)) } }))
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

private val MATCH_FIELDS = listOf("title" to "Title", "subtitle" to "Subtitle", "author" to "Author", "narrator" to "Narrator", "publisher" to "Publisher",
    "publishedYear" to "Publish year", "description" to "Description", "series" to "Series", "genres" to "Genres", "language" to "Language",
    "asin" to "ASIN", "isbn" to "ISBN", "cover" to "Cover")

/** The media update for the chosen fields of one provider result. */
fun matchPayload(result: JsonObject, chosen: Set<String>): JsonObject {
    val metadata = buildMap<String, JsonElement> {
        for (key in chosen) {
            val value = result[key]?.takeUnless { it is JsonNull } ?: continue
            when (key) {
                "cover" -> Unit
                "author" -> put("authors", named(result.text(key)))
                "narrator" -> put("narrators", element(splitList(result.text(key))))
                "series" -> put("series", JsonArray(result.objects(key).map { obj("name" to it.text("series"), "sequence" to it.text("sequence").ifEmpty { null }) }))
                "genres" -> put("genres", if (value is JsonArray) value else element(splitList(result.text(key))))
                else -> put(key, value)
            }
        }
    }
    return obj("metadata" to JsonObject(metadata))
}

/** How one field of a provider result reads to a person. */
private fun matchPreview(result: JsonObject, key: String): String = when (key) {
    "series" -> seriesToText(matchPayload(result, setOf(key)).objects("metadata.series"))
    "genres" -> matchPayload(result, setOf(key)).strings("metadata.genres").joinToString(", ")
    "description" -> android.text.Html.fromHtml(result.text(key), android.text.Html.FROM_HTML_MODE_COMPACT).toString().trim()
    else -> result.text(key)
}

@Composable
fun MatchScreen(id: String, nav: Nav) {
    val api = api() ?: return
    val task = rememberTask()
    var provider by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<JsonObject>?>(null) }
    var picked by remember { mutableStateOf<JsonObject?>(null) }
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    ItemPage(id, "Match", nav, "match") { item ->
        var title by remember { mutableStateOf(item.text("media.metadata.title")) }
        var author by remember { mutableStateOf(item.text("media.metadata.authorName")) }
        val selected = picked
        LaunchedEffect(item.text("libraryId")) {
            if (provider.isNotEmpty()) return@LaunchedEffect
            // As the web client does: start with the provider the library is set to.
            val own = if (isPodcast(item)) "" else runCatching { api.call("GET", "/api/libraries/${item.text("libraryId")}").text("provider") }.getOrDefault("")
            provider = own.ifEmpty { if (isPodcast(item)) "itunes" else "google" }
        }
        if (selected == null) {
            providerChoice(if (isPodcast(item)) "podcasts" else "books", provider) { provider = it }
            Input("Title or ASIN", title, { title = it })
            Input("Author", author, { author = it })
            Buttons {
                Button({
                    task {
                        val q = "provider=${api.query(provider)}&title=${api.query(title)}&author=${api.query(author)}&id=$id"
                        results = api.call("GET", "/api/search/${if (isPodcast(item)) "podcast?term=${api.query(title)}" else "books?$q"}").objects()
                    }
                }) { Text(L("Search")) }
                OutlinedButton({ task("Quick match finished") { api.call("POST", "/api/items/$id/match", obj("provider" to provider, "title" to title, "author" to author)) } }) { Text(L("Quick match")) }
            }
            if (results?.isEmpty() == true) Note(
                // The server reports a refused search as an empty one.
                if (provider == "google") "No results. Google Books often refuses servers; try another provider." else "No results")
            results?.forEach { r ->
                Line(r.text("title"), listOf(r.text("author").ifEmpty { r.text("artistName") }, r.text("publishedYear")).filter { it.isNotEmpty() }.joinToString(" · ")) {
                    picked = r; chosen = MATCH_FIELDS.map { it.first }.filter { r.at(it) != null }.toSet()
                }
            }
        } else {
            Note("Choose the fields to apply")
            MATCH_FIELDS.filter { selected.at(it.first) != null }.forEach { (key, label) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(key in chosen, { chosen = if (it) chosen + key else chosen - key })
                    Line(label, matchPreview(selected, key))
                }
            }
            Buttons {
                Button({
                    task("Applied") {
                        api.call("PATCH", "/api/items/$id/media", matchPayload(selected, chosen))
                        if ("cover" in chosen) api.call("POST", "/api/items/$id/cover", obj("url" to selected.text("cover")))
                        picked = null
                    }
                }, enabled = chosen.isNotEmpty()) { Text(L("Apply")) }
                OutlinedButton({ picked = null }) { Text(L("Back to results")) }
            }
        }
    }
}

@Composable
fun ChapterEditor(id: String, nav: Nav) {
    val api = api() ?: return
    val context = LocalContext.current
    ItemPage(id, "Chapters", nav, "chapters") { item ->
        val task = rememberTask()
        val duration = item.double("media.duration")
        var list by remember(item.at("media.chapters")) {
            mutableStateOf(item.objects("media.chapters").map { EditChapter(it.text("title"), it.double("start")) })
        }
        var shift by remember { mutableStateOf("") }
        var pattern by remember { mutableStateOf("") }
        var count by remember { mutableStateOf("") }
        var asin by remember { mutableStateOf(item.text("media.metadata.asin")) }
        var region by remember { mutableStateOf("us") }
        var found by remember { mutableStateOf<JsonElement?>(null) }
        var revision by remember { mutableIntStateOf(0) }
        fun update(next: List<EditChapter>) { list = next; revision++ }
        val errors = Chapters.errors(list, duration)

        Buttons {
            Button({ task("Chapters saved") { api.call("POST", "/api/items/$id/chapters", Chapters.payload(list, duration)) } }, enabled = errors.isEmpty()) { Text(L("Save")) }
            OutlinedButton({ update(Chapters.insertAfter(list, list.lastIndex, duration)) }) { Text(L("Add")) }
            OutlinedButton({ update(Chapters.fromTracks(item.objects("media.tracks").map { it.text("title") to it.double("duration") })) }) { Text(L("From tracks")) }
        }
        list.forEachIndexed { i, c ->
            key(i, revision) {
                var time by remember { mutableStateOf(formatTime(c.start)) }
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(8.dp)) {
                        Input("Chapter ${i + 1}", c.title, { t -> list = list.mapIndexed { j, o -> if (j == i) o.copy(title = t) else o } })
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            OutlinedTextField(time, { t ->
                                time = t
                                parseTime(t)?.let { s -> list = list.mapIndexed { j, o -> if (j == i) o.copy(start = s) else o } }
                            }, Modifier.weight(1f), label = { Text(L("Start")) }, singleLine = true, enabled = !c.locked)
                            TextButton({ update(Chapters.nudge(list, i, -1.0, duration)) }) { Text("-1s") }
                            TextButton({ update(Chapters.nudge(list, i, 1.0, duration)) }) { Text("+1s") }
                            Menu(listOf(
                                "Play from here" to { task { startPlayback(nav, context.graph, id) { context.graph.player.play(id, null, list[i].start) } }; Unit },
                                (if (c.locked) "Unlock" else "Lock") to { update(list.mapIndexed { j, o -> if (j == i) o.copy(locked = !o.locked) else o }) },
                                "Insert after" to { update(Chapters.insertAfter(list, i, duration)) },
                                "Remove" to { update(list.filterIndexed { j, _ -> j != i }) },
                            ))
                        }
                        errors[i]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
        Header("Shift unlocked chapters")
        Input("Seconds (may be negative)", shift, { shift = it })
        Button({ shift.toDoubleOrNull()?.let { update(Chapters.shift(list, it, duration)) } }, enabled = shift.toDoubleOrNull() != null) { Text(L("Shift")) }
        Header("Add many")
        Input("Title pattern, e.g. Part 01", pattern, { pattern = it })
        Input("How many", count, { count = it.filter(Char::isDigit).take(3) }, number = true)
        Button({
            var next = list
            Chapters.bulk(pattern, count.toInt()).forEach { title ->
                next = Chapters.insertAfter(next, next.lastIndex, duration).let { l -> l.dropLast(1) + l.last().copy(title = title) }
            }
            update(next)
        }, enabled = pattern.isNotBlank() && (count.toIntOrNull() ?: 0) > 0) { Text(L("Add chapters")) }
        Header("Look up by ASIN")
        Input("ASIN", asin, { asin = it })
        Choice("Region", region, listOf("us", "uk", "ca", "au", "fr", "de", "jp", "it", "in", "es").map { it to it.uppercase() }) { region = it }
        Button({
            task {
                val result = api.call("GET", "/api/search/chapters?asin=${api.query(asin.trim())}&region=$region")
                result.text("error").takeIf { it.isNotEmpty() }?.let { error(it) }
                found = result
            }
        }, enabled = asin.isNotBlank()) { Text(L("Look up")) }
        found?.let { result ->
            val titles = result.objects("chapters").map { it.text("title") }
            val intro = result.long("brandIntroDurationMs") / 1000.0
            val outro = result.long("brandOutroDurationMs") / 1000.0
            Note("${titles.size} chapters found")
            Buttons {
                Button({ update(result.objects("chapters").map { EditChapter(it.text("title"), it.double("startOffsetSec")) }); found = null }) { Text(L("Use all")) }
                OutlinedButton({ update(Chapters.mapTitles(list, titles)); found = null }) { Text(L("Titles only")) }
                if (intro > 0) OutlinedButton({
                    update(Chapters.removeBranding(result.objects("chapters").map { EditChapter(it.text("title"), it.double("startOffsetSec")) }, intro, outro, duration)); found = null
                }) { Text(L("Without branding")) }
            }
        }
    }
}

@Composable
fun FilesScreen(id: String, nav: Nav) {
    val api = api() ?: return
    val access = access()
    val context = LocalContext.current
    var probe by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf<String?>(null) }
    val task = rememberTask()
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val path = saving
        if (uri != null && path != null) task("File saved") { context.contentResolver.openOutputStream(uri)!!.use { api.download(path, it) } }
    }
    ItemPage(id, "Files", nav, "files") { item ->
        item.objects("libraryFiles").forEach { file ->
            val ino = file.text("ino")
            val name = file.text("metadata.relPath")
            Line(name, "${file.text("fileType")} · ${formatSize(file.long("metadata.size"))}", buildList {
                if (access.download) add("Download" to { saving = "/api/items/$id/file/$ino/download"; saver.launch(file.text("metadata.filename")) })
                if (file.text("fileType") == "audio" && access.admin) add("File info (ffprobe)" to {
                    task { probe = kotlinx.serialization.json.Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), api.call("GET", "/api/items/$id/ffprobe/$ino")) }
                })
                if (access.delete) add("Delete from server" to { saving = "delete:$ino" })
            })
        }
        val audio = item.objects("media.audioFiles")
        if (access.update && !isPodcast(item) && audio.size > 1) {
            Header("Track order")
            var order by remember(item.at("media.audioFiles")) { mutableStateOf(audio.sortedBy { it.long("index") }.map { it to it.bool("exclude") }) }
            order.forEachIndexed { i, (file, excluded) ->
                Line("${i + 1}. ${file.text("metadata.filename")}" + if (excluded) " (excluded)" else "", menu = listOf(
                    "Move up" to { order = order.moved(i, -1) }, "Move down" to { order = order.moved(i, 1) },
                    (if (excluded) "Include" else "Exclude") to { order = order.mapIndexed { j, p -> if (j == i) p.first to !excluded else p } },
                ))
            }
            Button({
                task("Track order saved") { api.call("PATCH", "/api/items/$id/tracks", obj("orderedFileData" to order.map { obj("ino" to it.first.text("ino"), "exclude" to it.second) })) }
            }) { Text(L("Save order")) }
        }
    }
    saving?.takeIf { it.startsWith("delete:") }?.let { target ->
        Confirm("Delete file", "The file is removed from the server's disk.", "Delete", { saving = null }) {
            task("File deleted") { api.call("DELETE", "/api/items/$id/file/${target.removePrefix("delete:")}") }
        }
    }
    probe?.let { text -> Sheet("File info", { probe = null }) { androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 480.dp)) { item { Text(text, style = MaterialTheme.typography.bodySmall) } } } }
}

@Composable
fun ToolsScreen(id: String, nav: Nav) {
    val api = api() ?: return
    val task = rememberTask()
    var codec by remember { mutableStateOf("aac") }
    var bitrate by remember { mutableStateOf("128k") }
    var channels by remember { mutableStateOf("2") }
    var backup by remember { mutableStateOf(true) }
    Page("Tools", nav) {
        Header("Embed metadata")
        Note("Writes the current details, cover and chapters into the audio files on the server.")
        Toggle("Back up the original files", backup) { backup = it }
        Danger("Embed metadata", "This rewrites the audio files on the server.") { task("Embedding started") { api.call("POST", "/api/tools/item/$id/embed-metadata?forceEmbedChapters=0&backup=${if (backup) 1 else 0}") } }
        Header("Make M4B")
        Choice("Codec", codec, listOf("aac" to "AAC", "copy" to "Copy", "opus" to "Opus")) { codec = it }
        Choice("Bitrate", bitrate, listOf("32k", "64k", "128k", "192k").map { it to it }) { bitrate = it }
        Choice("Channels", channels, listOf("1" to "Mono", "2" to "Stereo")) { channels = it }
        Buttons {
            Danger("Encode M4B", "The server encodes a new file and replaces the originals. This can take a long time.") {
                task("Encode started") { api.call("POST", "/api/tools/item/$id/encode-m4b?codec=$codec&bitrate=$bitrate&channels=$channels") }
            }
            OutlinedButton({ task("Encode cancelled") { api.call("DELETE", "/api/tools/item/$id/encode-m4b") } }) { Text(L("Cancel encode")) }
        }
        Header("Progress")
        TaskList()
    }
}

@Composable
fun TaskList() {
    Remote("/api/tasks") { data ->
        val tasks = data.objects("tasks")
        if (tasks.isEmpty()) Note("No running tasks")
        tasks.forEach { Line(it.text("title"), listOf(it.text("description"), if (it.bool("isFinished")) "Finished" else "Running", it.text("error")).filter(String::isNotEmpty).joinToString(" · ")) }
        TextButton({ refreshSignal.value++ }) { Text(L("Refresh")) }
    }
}

@Composable
fun EpisodesScreen(id: String, nav: Nav) {
    val api = api() ?: return
    val access = access()
    val task = rememberTask()
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var editing by remember { mutableStateOf<JsonObject?>(null) }
    var search by remember { mutableStateOf("") }
    var found by remember { mutableStateOf(emptyList<JsonObject>()) }
    ItemPage(id, "Episodes", nav) { item ->
        val current = editing
        if (current != null) {
            SaveForm(current, pinned = true, fields = listOf(Field("title", "Title", wide = true), Field("subtitle", "Subtitle"), Field("season", "Season"), Field("episode", "Episode"),
                Field("episodeType", "Type", Kind.CHOICE, listOf("full" to "Full", "trailer" to "Trailer", "bonus" to "Bonus")),
                Field("pubDate", "Published"), Field("description", "Show notes (HTML)", Kind.LONG))) { changed, _ ->
                api.call("PATCH", "/api/podcasts/$id/episode/${current.text("id")}", changed); editing = null
            }
            OutlinedButton({ editing = null }) { Text(L("Back")) }
            return@ItemPage
        }
        Buttons {
            Button({ task("Checked for new episodes") { api.call("GET", "/api/podcasts/$id/checknew?limit=3") } }) { Text(L("Check & download new")) }
            if (access.update) OutlinedButton({ task("Episodes matched") { api.call("POST", "/api/podcasts/$id/match-episodes?override=0") } }) { Text(L("Match episodes")) }
            OutlinedButton({ task("Queue cleared") { api.call("GET", "/api/podcasts/$id/clear-queue") } }) { Text(L("Clear queue")) }
        }
        Input("Search the feed for an episode", search, { search = it })
        Button({ task { found = api.call("GET", "/api/podcasts/$id/search-episode?title=${api.query(search)}").objects("episodes") } }, enabled = search.isNotBlank()) { Text(L("Search feed")) }
        found.forEach { match ->
            val episode = match.at("episode") as? JsonObject ?: match
            Line(episode.text("title"), episode.text("pubDate"), listOf("Download to server" to { task("Download queued") { api.call("POST", "/api/podcasts/$id/download-episodes", JsonArray(listOf(episode))) }; Unit }))
        }
        Header("On the server")
        item.objects("media.episodes").sortedByDescending { it.long("publishedAt") }.forEach { e ->
            val eid = e.text("id")
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (access.delete) Checkbox(eid in selected, { selected = if (it) selected + eid else selected - eid })
                Line(e.text("title"), e.text("pubDate"), if (access.update) listOf("Edit" to { editing = e }) else emptyList()) { nav.go("episode/$id/$eid") }
            }
        }
        if (selected.isNotEmpty()) Danger("Delete ${selected.size} episodes", "Their audio files are deleted from the server.") {
            task("Episodes deleted") { selected.forEach { api.call("DELETE", "/api/podcasts/$id/episode/$it?hard=1") }; selected = emptySet() }
        }
    }
}

@Composable
fun ScheduleScreen(id: String, nav: Nav) {
    val api = api() ?: return
    ItemPage(id, "Schedule", nav) { item ->
        val media = item.at("media") as JsonObject
        val initial = JsonObject(media.filterKeys { it in setOf("autoDownloadEpisodes", "autoDownloadSchedule", "maxEpisodesToKeep", "maxNewEpisodesToDownload", "lastEpisodeCheck") })
        SaveForm(initial, listOf(Field("autoDownloadEpisodes", "Auto-download new episodes", Kind.BOOL), Field("autoDownloadSchedule", "Check schedule", Kind.CRON),
            Field("maxEpisodesToKeep", "Episodes to keep (0 = all)", Kind.NUMBER), Field("maxNewEpisodesToDownload", "New episodes per check (0 = all)", Kind.NUMBER),
            Field("lastEpisodeCheck", "Look for episodes after (ms since 1970)", Kind.NUMBER))) { changed, _ -> api.call("PATCH", "/api/items/$id/media", changed) }
    }
}

@Composable
fun EditAuthor(id: String, nav: Nav) {
    val api = api() ?: return
    val access = access()
    val task = rememberTask()
    var url by remember { mutableStateOf("") }
    Page("Edit author", nav) {
        Remote("/api/authors/$id") { author ->
            val initial = JsonObject((author as JsonObject).filterKeys { it in setOf("name", "asin", "description") })
            SaveForm(initial, listOf(Field("name", "Name"), Field("asin", "ASIN"), Field("description", "Description", Kind.LONG))) { changed, _ -> api.call("PATCH", "/api/authors/$id", changed) }
            Header("Image")
            Input("Image URL", url, { url = it })
            Buttons {
                if (access.upload) Button({ task("Image updated") { api.call("POST", "/api/authors/$id/image", obj("url" to url.trim())) } }, enabled = url.isNotBlank()) { Text(L("Use URL")) }
                OutlinedButton({ task("Matched") { api.call("POST", "/api/authors/$id/match", if (author.text("asin").isNotEmpty()) obj("asin" to author.text("asin")) else obj("q" to author.text("name"))) } }) { Text(L("Match author")) }
                if (access.delete) Danger("Remove image") { task("Image removed") { api.call("DELETE", "/api/authors/$id/image") } }
                if (access.delete) Danger("Delete author") { task("Author deleted") { api.call("DELETE", "/api/authors/$id"); nav.back() } }
            }
        }
    }
}

@Composable
fun EditSeries(id: String, nav: Nav) {
    val api = api() ?: return
    Page("Edit series", nav) {
        Remote("/api/series/$id") { series ->
            val initial = JsonObject((series as JsonObject).filterKeys { it in setOf("name", "description") })
            SaveForm(initial, listOf(Field("name", "Name", wide = true), Field("description", "Description", Kind.LONG)), pinned = true) { changed, _ -> api.call("PATCH", "/api/series/$id", changed) }
        }
    }
}

@Composable
fun BatchEdit(ids: List<String>, nav: Nav) {
    val api = api() ?: return
    val access = access()
    val task = rememberTask()
    var value by remember { mutableStateOf(JsonObject(emptyMap())) }
    var provider by remember { mutableStateOf("") }
    LaunchedEffect(ids) {
        val own = runCatching { api.call("GET", "/api/libraries/${api.call("GET", "/api/items/${ids.first()}").text("libraryId")}").text("provider") }.getOrDefault("")
        if (provider.isEmpty()) provider = own.ifEmpty { "google" }
    }
    var hard by remember { mutableStateOf(false) }
    val chosen = obj("libraryItemIds" to ids)
    Page("${ids.size} selected", nav) {
        if (access.update) {
            Note("Only filled fields are applied, to every selected item.")
            Remote("/api/items/${ids.first()}") { first ->
                Suggestions(first.text("libraryId")) {
                    Form(value, { value = it }, detailFields(false).filter { it.path.substringAfter('.') in setOf("authors", "narrators", "series", "genres", "tags", "publisher", "publishedYear", "language") })
                }
            }
            Button({
                task("Updated ${ids.size} items") { // Emptied fields are left alone rather than cleared on every item.
                    val filled = fun(o: JsonObject) = JsonObject(o.filterValues { it !is JsonNull && !(it is JsonArray && it.isEmpty()) })
                    val body = JsonObject(filled(value).mapValues { if (it.value is JsonObject) filled(it.value as JsonObject) else it.value })
                    api.call("POST", "/api/items/batch/update", JsonArray(ids.map { obj("id" to it, "mediaPayload" to body) })); rememberSaved(body) }
            }, enabled = value.isNotEmpty()) { Text(L("Apply to all")) }
            Header("Maintenance")
            providerChoice("books", provider) { provider = it }
            Buttons {
                Button({ task("Quick match started") { api.call("POST", "/api/items/batch/quickmatch", obj("libraryItemIds" to ids, "options" to obj("provider" to provider))) } }) { Text(L("Quick match")) }
                OutlinedButton({ task("Rescan started") { api.call("POST", "/api/items/batch/scan", chosen) } }) { Text(L("Rescan")) }
                if (access.admin) Danger("Embed metadata", "This rewrites the audio files on the server.") { task("Embedding started") { api.call("POST", "/api/tools/batch/embed-metadata", chosen) } }
            }
        }
        if (access.delete) {
            Header("Delete")
            Toggle("Also delete files from the server's disk", hard) { hard = it }
            Danger("Delete ${ids.size} items", if (hard) "The items and their files are permanently deleted." else "The items are removed from the library database.") {
                task("Deleted") { api.call("POST", "/api/items/batch/delete?hard=${if (hard) 1 else 0}", chosen); nav.back() }
            }
        }
    }
}

private data class Pending(val title: String, val author: String, val series: String, val parts: List<UploadPart>)

@Composable
fun UploadScreen(library: Library, nav: Nav) {
    val api = api() ?: return
    val context = LocalContext.current
    val task = rememberTask()
    var folder by remember { mutableStateOf("") }
    var queue by remember { mutableStateOf(listOf<Pending>()) }
    var status by remember { mutableStateOf(mapOf<Pending, String>()) }
    var busy by remember { mutableStateOf(false) }
    var metadataProvider by remember { mutableStateOf("google") }

    fun add(path: String, parts: List<UploadPart>) {
        if (parts.isEmpty()) { message.value = L("No files found"); return }
        val guess = guessFromPath(path)
        queue = queue + Pending(guess.title, guess.author.orEmpty(), guess.series.orEmpty(), parts)
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val parts = uris.mapIndexed { i, uri -> uploadPart(context, uri, "$i") }
        if (parts.isNotEmpty()) add(parts.first().name.substringBeforeLast('.'), parts)
    }
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val root = uri?.let { DocumentFile.fromTreeUri(context, it) } ?: return@rememberLauncherForActivityResult
        val parts = root.listFiles().filter { it.isFile }.mapIndexed { i, f -> uploadPart(context, f.uri, "$i", f.name ?: "file$i") }
        add(root.name.orEmpty(), parts)
    }

    Page("Upload to ${library.name}", nav) {
        Remote("/api/libraries/${library.id}") { data ->
            val folders = data.objects("folders").map { it.text("id") to it.text("fullPath") }
            LaunchedEffect(data) { metadataProvider = data.text("provider").ifEmpty { "google" } }
            LaunchedEffect(folders) { if (folder.isEmpty()) folder = folders.firstOrNull()?.first.orEmpty() }
            Choice("Server folder", folder, folders) { folder = it }
        }
        Buttons {
            Button({ files.launch(arrayOf("*/*")) }) { Text(L("Add files")) }
            OutlinedButton({ tree.launch(null) }) { Text(L("Add a folder")) }
        }
        Suggestions(library.id) { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { queue.forEachIndexed { index, item ->
            fun change(next: Pending) { queue = queue.mapIndexed { i, p -> if (i == index) next else p } }
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(8.dp)) {
                    Input("Title", item.title, { change(item.copy(title = it)) })
                    SuggestInput("Author", item.author, "authors") { change(item.copy(author = it)) }
                    SuggestInput("Series", item.series, "series") { change(item.copy(series = it)) }
                    Note("${item.parts.size} files" + status[item]?.let { " · $it" }.orEmpty())
                    Buttons {
                        TextButton({
                            task {
                                val m = api.call("GET", "/api/search/books?title=${api.query(item.title)}&author=${api.query(item.author)}&provider=${api.query(metadataProvider)}").objects().firstOrNull()
                                    ?: error("No match found")
                                change(item.copy(title = m.text("title"), author = m.text("author")))
                            }
                        }) { Text(L("Fetch metadata")) }
                        TextButton({ queue = queue - item }) { Text(L("Remove")) }
                    }
                }
            }
        } } }
        Button({
            busy = true
            task {
                try {
                    // One at a time; a failed one stays in the list to be retried.
                    for (item in queue) {
                        status = status + (item to "Uploading…")
                        try {
                            api.upload("/api/upload", mapOf("title" to item.title, "author" to item.author, "series" to item.series, "folder" to folder, "library" to library.id)
                                .filterValues { it.isNotEmpty() }, item.parts)
                            queue = queue - item
                            message.value = "Uploaded ${item.title}"
                        } catch (e: Exception) {
                            status = status + (item to "Failed: ${e.message}")
                        }
                    }
                } finally { busy = false }
            }
        }, Modifier.fillMaxWidth(), enabled = !busy && folder.isNotEmpty() && queue.isNotEmpty() && queue.all { it.title.isNotBlank() }) { Text(if (busy) "Uploading…" else "Upload") }
        Note("Keep the app open until uploading finishes.")
    }
}
