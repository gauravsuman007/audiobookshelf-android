package org.abs.app.ui.web

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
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

/** Runs a server action, reports the outcome in the snackbar and reloads lists. */
class Task(private val launch: (suspend () -> Unit) -> Unit) {
    operator fun invoke(done: String? = null, block: suspend () -> Unit) = launch {
        try {
            block()
            done?.let { message.value = L(it) }
            refreshSignal.value++
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message.value = e.message ?: e.javaClass.simpleName
        }
    }
}

@Composable fun rememberTask(): Task {
    // The app scope, so leaving the screen does not cancel a save or an upload half way.
    val scope = LocalContext.current.graph.scope
    return remember { Task { block -> scope.launch { block() } } }
}

@Composable
fun Page(title: String, nav: Nav, actions: @Composable RowScope.() -> Unit = {}, body: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        BackBar(title, nav::back, actions)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp), content = body)
    }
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

@Composable fun Header(text: String) = Text(L(text), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
@Composable fun Note(text: String) = Text(L(text), style = MaterialTheme.typography.bodySmall)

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

/** A list row: text wraps or truncates, at most one trailing control. */
@Composable
fun Line(title: String, subtitle: String = "", menu: List<Pair<String, () -> Unit>> = emptyList(), onClick: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 48.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
            Text(title, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (menu.isNotEmpty()) Menu(menu)
    }
}

@Composable
fun Input(label: String, value: String, onChange: (String) -> Unit, lines: Int = 1, number: Boolean = false, secret: Boolean = false) =
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(L(label)) }, singleLine = lines == 1, minLines = lines, maxLines = if (lines == 1) 1 else 8,
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else if (secret) KeyboardType.Password else KeyboardType.Text, autoCorrectEnabled = !secret),
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)

@Composable
fun Choice(label: String, value: String, options: List<Pair<String, String>>, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton({ open = true }, Modifier.fillMaxWidth()) {
            Text("${L(label)}: ${options.firstOrNull { it.first == value }?.second?.let { L(it) } ?: value.ifEmpty { L("none") }}", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Filled.ArrowDropDown, null)
        }
        DropdownMenu(open, { open = false }) { options.forEach { (key, name) -> DropdownMenuItem({ Text(L(name)) }, { open = false; onPick(key) }) } }
    }
}

enum class Kind { TEXT, LONG, NUMBER, BOOL, LIST, NAMES, SERIES, SECRET, CHOICE, CRON }

data class Field(val path: String, val label: String, val kind: Kind = Kind.TEXT, val options: List<Pair<String, String>> = emptyList())

/** Edits a JSON object through [fields]; keys without a field are kept untouched. */
@Composable
fun Form(value: JsonObject, onChange: (JsonObject) -> Unit, fields: List<Field>) {
    fields.forEach { f ->
        fun set(element: JsonElement) = onChange(value.with(f.path, element))
        when (f.kind) {
            Kind.BOOL -> Toggle(f.label, value.bool(f.path)) { set(JsonPrimitive(it)) }
            Kind.CHOICE -> Choice(f.label, value.text(f.path), f.options) { set(JsonPrimitive(it)) }
            Kind.CRON -> CronInput(f.label, value.text(f.path)) { set(if (it.isEmpty()) JsonPrimitive(false) else JsonPrimitive(it)) }
            else -> {
                // The typed text is kept as is; the converted value goes into the object.
                var text by remember(f.path) {
                    mutableStateOf(when (f.kind) {
                        Kind.LIST -> value.strings(f.path).joinToString(", ")
                        Kind.NAMES -> value.objects(f.path).joinToString(", ") { it.text("name") }
                        Kind.SERIES -> seriesToText(value.objects(f.path))
                        else -> value.text(f.path)
                    })
                }
                Input(f.label, text, {
                    text = it
                    set(when (f.kind) {
                        Kind.LIST -> JsonArray(splitList(it).map(::JsonPrimitive))
                        Kind.NAMES -> named(it)
                        Kind.SERIES -> seriesFromText(it)
                        Kind.NUMBER -> it.toLongOrNull()?.let(::JsonPrimitive) ?: it.toDoubleOrNull()?.let(::JsonPrimitive) ?: JsonNull
                        else -> if (it.isEmpty()) JsonNull else JsonPrimitive(it)
                    })
                }, lines = if (f.kind == Kind.LONG) 4 else 1, number = f.kind == Kind.NUMBER, secret = f.kind == Kind.SECRET)
            }
        }
    }
}

/** A form with its own state and a Save button that sends only what changed. */
@Composable
fun SaveForm(initial: JsonObject, fields: List<Field>, label: String = "Save", onSave: suspend (changed: JsonObject, all: JsonObject) -> Unit) {
    val task = rememberTask()
    var value by remember(initial) { mutableStateOf(initial) }
    Form(value, { value = it }, fields)
    val changed = changes(initial, value)
    Button({ task("Saved") { onSave(changed, value) } }, Modifier.fillMaxWidth(), enabled = changed.isNotEmpty()) { Text(L(label)) }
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
