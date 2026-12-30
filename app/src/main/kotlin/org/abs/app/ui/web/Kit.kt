package org.abs.app.ui.web

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import org.abs.app.data.Loaded
import org.abs.app.graph
import org.abs.app.ui.*
import org.abs.model.*
import org.abs.network.AbsApi

// Small building blocks shared by the editing and administration screens. Everything stacks
// vertically or wraps, so nothing needs more width than a phone has.

@Composable fun api(): AbsApi? = LocalContext.current.graph.session()?.api

@Composable fun access(): Access {
    val repo = LocalContext.current.graph.session()?.repo ?: return Access()
    val state by load(repo.scope) { repo.me() }
    return (state as? LoadState.Ready)?.value?.access ?: Access()
}

/** How many server actions are running, for the progress bar at the top of a page. */
private val running = MutableStateFlow(0)

/** Runs a server action, reports the outcome in the snackbar and reloads lists. */
class Task(private val launch: (suspend () -> Unit) -> Unit) {
    operator fun invoke(done: String? = null, block: suspend () -> Unit) = launch {
        running.update { it + 1 }
        try {
            block()
            done?.let { message.value = L(it) }
            refreshSignal.value++
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message.value = e.message ?: e.javaClass.simpleName
        } finally {
            running.update { it - 1 }
        }
    }
}

@Composable fun rememberTask(): Task {
    // The app scope, so leaving the screen does not cancel a save or an upload half way.
    val scope = LocalContext.current.graph.scope
    return remember { Task { block -> scope.launch { block() } } }
}

/** What a form on a page tells the page: whether there are unsaved edits, and the bar that saves them. */
class PageState {
    var dirty by mutableStateOf(false)
    var bar by mutableStateOf<(@Composable () -> Unit)?>(null)
}
val LocalPage = compositionLocalOf<PageState?> { null }

/** Forms and lists stay readable on tablets instead of stretching across the screen. */
private val CONTENT_WIDTH = 720.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Page(title: String, nav: Nav, actions: @Composable RowScope.() -> Unit = {}, top: @Composable () -> Unit = {}, body: @Composable ColumnScope.() -> Unit) {
    val page = remember { PageState() }
    var leaving by remember { mutableStateOf(false) }
    val busy by running.collectAsState()
    fun back() { if (page.dirty) leaving = true else nav.back() }
    BackHandler(page.dirty) { leaving = true }
    CompositionLocalProvider(LocalPage provides page) {
        Column(Modifier.fillMaxSize().imePadding()) {
            BackBar(title, ::back, actions)
            top()
            Box(Modifier.fillMaxWidth().height(4.dp)) { if (busy > 0) LinearProgressIndicator(Modifier.fillMaxWidth()) }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = CONTENT_WIDTH).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(10.dp), content = body)
            }
            // The keyboard leaves little room, above all in landscape; the bar returns when it closes.
            if (!WindowInsets.isImeVisible) page.bar?.invoke()
        }
    }
    if (leaving) Confirm("Discard changes?", "Your edits have not been saved.", "Discard", { leaving = false }) { page.dirty = false; nav.back() }
}

/** GETs [path] and shows it; reloads after any [Task]. */
@Composable
fun Remote(path: String, body: @Composable (JsonElement) -> Unit) {
    val api = api() ?: return
    val state by load(path) { Loaded(api.call("GET", path), false) }
    when (val s = state) {
        LoadState.Busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
        is LoadState.Failed -> Column { Text(s.message, color = MaterialTheme.colorScheme.error); TextButton({ refreshSignal.value++ }) { Text(L("Retry")) } }
        is LoadState.Ready -> body(s.value)
    }
}

@Composable fun Header(text: String) = Text(L(text), Modifier.padding(top = 16.dp, start = 4.dp), style = MaterialTheme.typography.titleMedium,
    fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
@Composable fun Note(text: String) = Text(L(text), Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@OptIn(ExperimentalLayoutApi::class)
@Composable fun Buttons(content: @Composable FlowRowScope.() -> Unit) =
    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), content = content)

/** A button that asks first. */
@Composable
fun Danger(label: String, question: String = "This cannot be undone.", onConfirm: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    OutlinedButton({ asking = true }, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text(L(label)) }
    if (asking) Confirm(label, question, label, { asking = false }, onConfirm)
}

@Composable
fun Menu(items: List<Pair<String, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }) { Icon(Icons.Filled.MoreVert, L("More options")) }
        DropdownMenu(open, { open = false }) { items.forEach { (label, action) -> DropdownMenuItem({ Text(L(label)) }, { open = false; action() }) } }
    }
}

/** A list row on its own card: text wraps or truncates, at most one trailing control. */
@Composable
fun Line(title: String, subtitle: String = "", menu: List<Pair<String, () -> Unit>> = emptyList(), modifier: Modifier = Modifier, icon: ImageVector? = null, onClick: (() -> Unit)? = null) {
    Surface(modifier.fillMaxWidth().padding(vertical = 2.dp), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, Modifier.padding(end = 16.dp), MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(title, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (menu.isNotEmpty()) Menu(menu)
            else if (onClick != null) Icon(Icons.Filled.ChevronRight, null, Modifier.padding(end = 8.dp), MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Equal tiles, as many to a row as fit. */
@Composable
fun Tiles(tiles: List<Triple<ImageVector, String, () -> Unit>>) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = (maxWidth / 112.dp).toInt().coerceIn(2, 6)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            tiles.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), Arrangement.spacedBy(8.dp)) {
                    row.forEach { (icon, label, action) ->
                        Surface(action, Modifier.weight(1f).fillMaxHeight(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                            Column(Modifier.padding(horizontal = 8.dp, vertical = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                                Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
                                Text(L(label), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                            }
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
fun Input(label: String, value: String, onChange: (String) -> Unit, lines: Int = 1, number: Boolean = false, secret: Boolean = false) =
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(L(label)) }, singleLine = lines == 1, minLines = lines, maxLines = if (lines == 1) 1 else 8,
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else if (secret) KeyboardType.Password else KeyboardType.Text, autoCorrectEnabled = !secret),
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Choice(label: String, value: String, options: List<Pair<String, String>>, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, { open = it }, Modifier.fillMaxWidth()) {
        OutlinedTextField(options.firstOrNull { it.first == value }?.second?.let { L(it) } ?: value.ifEmpty { L("none") }, {},
            Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(), readOnly = true, singleLine = true,
            label = { Text(L(label)) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) })
        ExposedDropdownMenu(open, { open = false }) { options.forEach { (key, name) -> DropdownMenuItem({ Text(L(name)) }, { open = false; onPick(key) }) } }
    }
}

enum class Kind { TEXT, LONG, NUMBER, BOOL, LIST, NAMES, SERIES, SECRET, CHOICE, CRON }

/** [source] names the existing values to suggest; [wide] fields take a whole row. */
data class Field(val path: String, val label: String, val kind: Kind = Kind.TEXT, val options: List<Pair<String, String>> = emptyList(),
    val source: String = "", val wide: Boolean = false)

/** Edits a JSON object through [fields]; keys without a field are kept untouched. Two columns where there is room. */
@Composable
fun Form(value: JsonObject, onChange: (JsonObject) -> Unit, fields: List<Field>) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 560.dp) 2 else 1
        val rows = buildList<List<Field>> {
            for (f in fields) {
                val full = f.wide || f.kind in setOf(Kind.LONG, Kind.SERIES, Kind.CRON)
                val last = lastOrNull()
                if (!full && columns == 2 && last != null && last.size == 1 && !(last[0].wide || last[0].kind in setOf(Kind.LONG, Kind.SERIES, Kind.CRON))) this[lastIndex] = last + f
                else add(listOf(f))
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            rows.forEach { row ->
                key(row.first().path) {
                    if (row.size == 1) FieldInput(value, onChange, row[0])
                    else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { row.forEach { Box(Modifier.weight(1f)) { FieldInput(value, onChange, it) } } }
                }
            }
        }
    }
}

@Composable
private fun FieldInput(value: JsonObject, onChange: (JsonObject) -> Unit, f: Field) {
    fun set(element: JsonElement) = onChange(value.with(f.path, element))
    when (f.kind) {
        Kind.BOOL -> Toggle(f.label, value.bool(f.path)) { set(JsonPrimitive(it)) }
        Kind.CHOICE -> Choice(f.label, value.text(f.path), f.options) { set(JsonPrimitive(it)) }
        Kind.CRON -> CronInput(f.label, value.text(f.path)) { set(if (it.isEmpty()) JsonPrimitive(false) else JsonPrimitive(it)) }
        Kind.LIST -> ChipsInput(f.label, value.strings(f.path), f.source) { set(JsonArray(it.map(::JsonPrimitive))) }
        Kind.NAMES -> ChipsInput(f.label, value.objects(f.path).map { it.text("name") }, f.source) { names ->
            val old = value.objects(f.path)
            set(JsonArray(names.map { n -> old.firstOrNull { it.text("name") == n } ?: obj("name" to n) }))
        }
        Kind.SERIES -> SeriesInput(f.label, value.objects(f.path), ::set)
        else -> {
            fun convert(text: String): JsonElement = when {
                f.kind == Kind.NUMBER -> text.toLongOrNull()?.let(::JsonPrimitive) ?: text.toDoubleOrNull()?.let(::JsonPrimitive) ?: JsonNull
                text.isEmpty() -> JsonNull
                else -> JsonPrimitive(text)
            }
            // The typed text is kept as is; it is only replaced when the value changes from outside.
            var text by remember { mutableStateOf(value.text(f.path)) }
            if (convert(text) != (value.at(f.path) ?: JsonNull) && convert(text).text() != value.text(f.path)) text = value.text(f.path)
            val type = { next: String -> text = next; set(convert(next)) }
            if (f.source.isNotEmpty()) SuggestInput(f.label, text, f.source, type)
            else Input(f.label, text, type, lines = if (f.kind == Kind.LONG) 4 else 1, number = f.kind == Kind.NUMBER, secret = f.kind == Kind.SECRET)
        }
    }
}

/**
 * A form with its own state and a Save button that sends only what changed. With [pinned] the button
 * stays at the bottom of the page and leaving with unsaved edits asks first.
 */
@Composable
fun SaveForm(initial: JsonObject, fields: List<Field>, label: String = "Save", pinned: Boolean = false, onSave: suspend (changed: JsonObject, all: JsonObject) -> Unit) {
    val task = rememberTask()
    var base by remember { mutableStateOf(initial) }
    var value by remember { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    // Reloads (after another action, or a server event) keep what has been typed but not saved.
    if (initial != base) { value = overlay(initial, changes(base, value)); base = initial }
    Form(value, { value = it }, fields)
    val changed = changes(base, value)
    val focus = LocalFocusManager.current
    val save = {
        focus.clearFocus()
        saving = true
        task("Saved") {
            try { onSave(changed, value); rememberSaved(changed); base = value } finally { saving = false }
        }
        Unit
    }
    val button = @Composable { modifier: Modifier ->
        Button(save, modifier, enabled = changed.isNotEmpty() && !saving) { Text(L(if (saving) "Saving…" else label)) }
    }
    val page = LocalPage.current
    if (pinned && page != null) {
        SideEffect {
            page.dirty = changed.isNotEmpty()
            page.bar = {
                Surface(tonalElevation = 3.dp, shadowElevation = 6.dp) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Alignment.Center) { button(Modifier.widthIn(max = CONTENT_WIDTH).fillMaxWidth()) }
                }
            }
        }
        DisposableEffect(Unit) { onDispose { page.dirty = false; page.bar = null } }
    } else button(Modifier.fillMaxWidth())
}

@Composable
fun CronInput(label: String, value: String, onChange: (String) -> Unit) {
    var text by remember { mutableStateOf(if (value == "false") "" else value) }
    fun set(next: String) { text = next; if (next.isEmpty() || Cron.isValid(next)) onChange(next) }
    Input(L("{0} (cron, empty = off)", L(label)), text, ::set)
    if (text.isNotEmpty() && !Cron.isValid(text)) Text(L("Not a valid 5-field cron expression"), color = MaterialTheme.colorScheme.error)
    Choice("Preset", text, Cron.presets.map { it.second to it.first } + ("" to "Off"), ::set)
}

fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { (k, v) -> k to element(v) })
fun element(v: Any?): JsonElement = when (v) {
    null -> JsonNull
    is JsonElement -> v
    is String -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is Boolean -> JsonPrimitive(v)
    is List<*> -> JsonArray(v.map(::element))
    else -> error("Unsupported JSON value")
}
