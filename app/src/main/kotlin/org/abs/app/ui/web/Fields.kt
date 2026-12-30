package org.abs.app.ui.web

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*
import org.abs.app.ui.*
import org.abs.model.*

/** Values already in a library, offered while typing. Keys are those of the server's filter data. */
val LocalSuggestions = compositionLocalOf<Map<String, List<String>>> { emptyMap() }

/**
 * The server caches its filter data and is slow to list a value that was just saved, so what was
 * saved while the app has been running is remembered and offered too.
 */
private val saved = mutableMapOf<String, MutableSet<String>>()

fun rememberSaved(body: JsonElement) {
    val metadata = body.at("metadata") ?: body
    fun add(key: String, values: List<String>) { saved.getOrPut(key) { mutableSetOf() }.addAll(values.filter { it.isNotBlank() }) }
    add("series", metadata.objects("series").map { it.text("name") })
    add("authors", metadata.objects("authors").map { it.text("name") })
    add("narrators", metadata.strings("narrators"))
    add("genres", metadata.strings("genres"))
    add("tags", body.strings("tags"))
    add("publishers", listOf(metadata.text("publisher")))
    add("languages", listOf(metadata.text("language")))
}

/** Loads the suggestions of [libraryId] for every field inside [content]. */
@Composable
fun Suggestions(libraryId: String, content: @Composable () -> Unit) {
    val api = api()
    var found by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    val revision by refreshSignal.collectAsState()
    LaunchedEffect(libraryId, revision) {
        if (api == null || libraryId.isEmpty()) return@LaunchedEffect
        // Without them the fields still work as plain text, so a failure is not reported.
        runCatching { api.call("GET", "/api/libraries/$libraryId/filterdata") }.onSuccess { data ->
            found = listOf("series", "authors").associateWith { key -> data.objects(key).map { it.text("name") } + saved[key].orEmpty() } +
                listOf("narrators", "genres", "tags", "publishers", "languages").associateWith { key -> data.strings(key) + saved[key].orEmpty() }
        }
    }
    CompositionLocalProvider(LocalSuggestions provides found, content = content)
}

/**
 * Scrolls a focused field and the matches under it above the keyboard. Runs again as the keyboard
 * slides up and as the list changes.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.keepVisible(focused: Boolean, matches: List<String>): Modifier {
    val requester = remember { BringIntoViewRequester() }
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(focused, matches, keyboard) { if (focused) requester.bringIntoView() }
    return bringIntoViewRequester(requester)
}

/** The matches listed under a focused field. Inline rather than in a popup, so the keyboard stays up. */
@Composable
private fun SuggestionList(options: List<String>, onPick: (String) -> Unit) {
    if (options.isEmpty()) return
    Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 2.dp) {
        Column {
            options.forEach {
                Text(it, Modifier.fillMaxWidth().clickable { onPick(it) }.padding(horizontal = 16.dp, vertical = 14.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A text field that offers existing values. */
@Composable
fun SuggestInput(label: String, value: String, source: String, onChange: (String) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val all = LocalSuggestions.current[source].orEmpty()
    val matches = if (focused) suggest(all, value) else emptyList()
    Column(Modifier.fillMaxWidth().keepVisible(focused, matches)) {
        OutlinedTextField(value, onChange, Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }, label = { Text(L(label)) }, singleLine = true)
        SuggestionList(matches, onChange)
    }
}

/**
 * Several values as removable chips. Text that has been typed but not added yet counts as a value,
 * so pressing Save straight after typing does not lose it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipsInput(label: String, values: List<String>, source: String, onChange: (List<String>) -> Unit) {
    var chips by remember { mutableStateOf(values) }
    var typed by remember { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    fun all(c: List<String>, t: String) = (c + t.trim()).filter { it.isNotEmpty() }.distinct()
    // Changed from outside (a reload): start again from what is there now.
    if (values != all(chips, typed)) { chips = values; typed = "" }
    fun emit(c: List<String>, t: String) { chips = c; typed = t; onChange(all(c, t)) }
    fun add(text: String) = emit(all(chips, text), "")
    val options = LocalSuggestions.current[source].orEmpty()
    val matches = if (focused) suggest(options, typed, chips) else emptyList()
    Column(Modifier.fillMaxWidth().keepVisible(focused, matches)) {
        OutlinedTextField(
            typed,
            { t ->
                // A comma ends a value, as in the plain text field this replaces.
                if (',' in t) emit(all(chips + splitList(t.substringBeforeLast(',')), ""), t.substringAfterLast(',').trimStart())
                else emit(chips, t)
            },
            Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused; if (!it.isFocused && typed.isNotBlank()) add(typed) },
            label = { Text(L(label)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions { add(typed) },
            trailingIcon = if (typed.isBlank()) null else { { IconButton({ add(typed) }) { Icon(Icons.Filled.Add, L("Add")) } } },
        )
        SuggestionList(matches, ::add)
        if (chips.isNotEmpty()) FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            chips.forEach { chip ->
                InputChip(false, { emit(chips - chip, typed) }, { Text(chip, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingIcon = { Icon(Icons.Filled.Close, L("Remove"), Modifier.size(InputChipDefaults.IconSize)) })
            }
        }
    }
}

/** One row per series: its name, offered from the library, and the book's number in it. */
@Composable
fun SeriesInput(label: String, value: List<JsonObject>, onChange: (JsonArray) -> Unit) {
    fun entry(name: String, sequence: String) = obj("name" to name, "sequence" to sequence.ifEmpty { null })
    fun clean(rows: List<Pair<String, String>>) = rows.map { it.first.trim() to it.second.trim() }.filter { it.first.isNotEmpty() }
    fun read() = value.map { it.text("name") to it.text("sequence") }
    var rows by remember { mutableStateOf(read().ifEmpty { listOf("" to "") }) }
    if (clean(read()) != clean(rows)) rows = read().ifEmpty { listOf("" to "") }
    fun emit(next: List<Pair<String, String>>) {
        rows = next
        // Untouched entries keep their ids; changed ones are matched by the server on the name.
        onChange(JsonArray(clean(next).map { (name, sequence) ->
            value.firstOrNull { it.text("name") == name && it.text("sequence") == sequence } ?: entry(name, sequence)
        }))
    }
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        rows.forEachIndexed { i, (name, sequence) ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.weight(1f)) { SuggestInput(label, name, "series") { n -> emit(rows.mapIndexed { j, r -> if (j == i) n to r.second else r }) } }
                OutlinedTextField(sequence, { s -> emit(rows.mapIndexed { j, r -> if (j == i) r.first to s else r }) }, Modifier.width(88.dp),
                    label = { Text("#") }, singleLine = true)
                if (rows.size > 1 || name.isNotEmpty()) IconButton({ emit(rows.filterIndexed { j, _ -> j != i }.ifEmpty { listOf("" to "") }) }, Modifier.padding(top = 8.dp)) {
                    Icon(Icons.Filled.Close, L("Remove"))
                }
            }
        }
        if (rows.last().first.isNotBlank()) TextButton({ rows = rows + ("" to "") }) { Icon(Icons.Filled.Add, null); Spacer(Modifier.width(8.dp)); Text(L("Add series")) }
    }
}
