package org.abs.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.abs.app.data.Loaded
import org.abs.app.graph
import org.abs.model.*
import org.abs.network.AbsJson

val LocalStrings = staticCompositionLocalOf { Translations(emptyMap(), emptyMap()) }

/** The active translations, readable from menus and callbacks that are not composable. */
var activeStrings by androidx.compose.runtime.mutableStateOf(Translations(emptyMap(), emptyMap()))

/** A fixed interface phrase in the chosen language. Not for titles or other server content. */
fun L(english: String, vararg args: Any) = activeStrings.phrase(english, *args)

fun loadTranslations(context: Context, language: String): Translations {
    fun read(name: String): Map<String, String> = runCatching {
        context.assets.open("strings/$name.json").bufferedReader().use { r ->
            AbsJson.parseToJsonElement(r.readText()).jsonObject.mapValues { it.value.jsonPrimitive.content }
        }
    }.getOrDefault(emptyMap())
    val files = context.assets.list("strings").orEmpty().map { it.removeSuffix(".json") }
    val tag = language.ifEmpty { context.resources.configuration.locales[0].toLanguageTag() }
    val file = Translations.fileFor(tag, files)
    val phrases = runCatching { context.assets.open("i18n/$file.json") }.map { stream ->
        stream.bufferedReader().use { r -> AbsJson.parseToJsonElement(r.readText()).jsonObject.mapValues { it.value.jsonPrimitive.content } }
    }.getOrDefault(emptyMap())
    return Translations(read(file), read("en-us"), phrases)
}

@Composable fun tr(key: String, default: String, vararg args: Any) = LocalStrings.current.get(key, default, *args)

/** Bumped by pull-to-refresh style actions and server socket events. */
val refreshSignal = MutableStateFlow(0)

sealed interface LoadState<out T> {
    data object Busy : LoadState<Nothing>
    data class Ready<T>(val value: T, val stale: Boolean) : LoadState<T>
    data class Failed(val message: String) : LoadState<Nothing>
}

private val recent = android.util.LruCache<List<Any?>, LoadState.Ready<*>>(40)

@Composable
fun <T> load(vararg keys: Any?, block: suspend () -> Loaded<T>): State<LoadState<T>> {
    val signal by refreshSignal.collectAsState()
    // What this place last showed is drawn at once, so going back does not flash a spinner.
    val place = listOf(currentCompositeKeyHash, LocalContext.current.graph.session()?.repo?.scope, *keys)
    val state = remember(*keys) {
        @Suppress("UNCHECKED_CAST")
        mutableStateOf(recent[place] as LoadState.Ready<T>? ?: LoadState.Busy as LoadState<T>)
    }
    LaunchedEffect(*keys, signal) {
        state.value = try {
            block().let { LoadState.Ready(it.value, it.stale).also { ready -> recent.put(place, ready) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.value as? LoadState.Ready ?: LoadState.Failed(e.message ?: e.javaClass.simpleName)
        }
    }
    return state
}

@Composable
fun <T> Content(state: LoadState<T>, body: @Composable (T) -> Unit) {
    when (state) {
        LoadState.Busy -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        is LoadState.Failed -> Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Text(state.message, textAlign = TextAlign.Center)
            TextButton({ refreshSignal.value++ }) { Text(tr("ButtonRetry", "Retry")) }
        }
        is LoadState.Ready -> Column(Modifier.fillMaxSize()) {
            if (state.stale) Text(tr("MessageOffline", "Offline: showing saved data"), Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.tertiaryContainer).padding(8.dp))
            body(state.value)
        }
    }
}

@Composable
fun Empty(text: String) = Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) { Text(L(text), textAlign = TextAlign.Center) }

@Composable
fun rememberImageLoader(): ImageLoader {
    val context = LocalContext.current
    val connections by context.graph.connections.flow.collectAsState()
    return remember(connections.activeId) {
        val client = context.graph.session()?.http ?: okhttp3.OkHttpClient()
        ImageLoader.Builder(context).components { add(OkHttpNetworkFetcherFactory(callFactory = { client })) }.build()
    }
}

val LocalImages = staticCompositionLocalOf<ImageLoader?> { null }

/**
 * A soft copy of a picture to fill the space around or behind it. It is decoded a few pixels wide
 * and stretched, which looks blurred on every Android version and costs almost nothing per frame.
 */
@Composable
fun Backdrop(model: Any?, modifier: Modifier = Modifier, alpha: Float = 0.45f) {
    val loader = LocalImages.current ?: return
    val context = LocalContext.current
    val request = remember(model) { ImageRequest.Builder(context).data(model).size(24).memoryCacheKey("soft:$model").crossfade(Motion.QUICK).build() }
    AsyncImage(request, null, loader, modifier, contentScale = ContentScale.Crop, alpha = alpha, filterQuality = androidx.compose.ui.graphics.FilterQuality.High)
}

/** Width divided by height of book covers in the open library. */
var coverShape by mutableFloatStateOf(1f)

/**
 * The whole picture is always visible; where its shape differs from the frame, a blurred copy fills
 * the rest. The name is shown only while there is no picture. [crop] fills the frame instead.
 */
@Composable
fun Cover(model: Any?, label: String, modifier: Modifier = Modifier, crop: Boolean = false, corner: Dp = 12.dp) {
    val loader = LocalImages.current ?: return
    val context = LocalContext.current
    var loaded by remember(model) { mutableStateOf(false) }
    Box(modifier.clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
        if (!loaded) Text(label, Modifier.padding(6.dp), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, maxLines = 4)
        val request = remember(model) { ImageRequest.Builder(context).data(model).crossfade(Motion.QUICK).build() }
        if (loaded && !crop) Backdrop(model, Modifier.matchParentSize(), 0.7f)
        AsyncImage(request, label, loader, Modifier.matchParentSize(), contentScale = if (crop) ContentScale.Crop else ContentScale.Fit,
            onSuccess = { loaded = true })
    }
}

/** Width over height of pictures already seen, so a page coming back is laid out right at once. */
private val ratios = HashMap<String, Float>()

/**
 * The artwork in its own shape, as large as [modifier] allows. [art] is applied to the picture
 * itself, so a zoom starts and ends exactly on it.
 */
@Composable
fun ArtCover(
    model: Any?, label: String, modifier: Modifier = Modifier, art: Modifier = Modifier, corner: Dp = 12.dp,
    align: Alignment = Alignment.Center, overlay: @Composable BoxScope.() -> Unit = {},
) {
    val loader = LocalImages.current ?: return
    val context = LocalContext.current
    val key = model.toString()
    var ratio by remember(key) { mutableFloatStateOf(ratios[key] ?: coverShape) }
    var loaded by remember(key) { mutableStateOf(key in ratios) }
    Box(modifier, align) {
        Box(Modifier.aspectRatio(ratio).then(art).clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
            if (!loaded) Text(label, Modifier.padding(6.dp), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 4)
            val request = remember(model) { ImageRequest.Builder(context).data(model).crossfade(Motion.QUICK).build() }
            AsyncImage(request, label, loader, Modifier.matchParentSize(), contentScale = ContentScale.Fit, onSuccess = {
                val size = it.painter.intrinsicSize
                if (size.width > 0 && size.height > 0) { ratio = (size.width / size.height).coerceIn(0.4f, 2f); ratios[key] = ratio }
                loaded = true
            })
            overlay()
        }
    }
}

/** How wide a book is on a shelf or in a grid. */
@Composable
fun cardWidth(): Dp = if (androidx.compose.ui.platform.LocalConfiguration.current.smallestScreenWidthDp >= 600) 200.dp else 164.dp

/** The space a grid cell gives its art: tall in a library of book-shaped covers, else square, so no gap is left above. */
fun cardShape() = if (coverShape < 1f) 0.75f else 1f

/** A thin bar along the bottom of a cover. */
@Composable
fun CoverProgress(fraction: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(4.dp).background(MaterialTheme.colorScheme.primary))
}

@Composable
fun coverUrl(itemId: String): String? = LocalContext.current.graph.session()?.api?.coverUrl(itemId)

@Composable
fun BookCard(item: LibraryItem, progress: MediaProgress?, downloaded: Boolean, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null, natural: Boolean = false, onClick: () -> Unit) {
    val shelf = LocalContext.current.graph.settings.flow.collectAsState().value.bookshelfView
    val zoom = zoomSource()
    Column(modifier.combined({ zoom.tap(); onClick() }, onLongClick).padding(6.dp)) {
        // On a shelf the card is as tall as its cover; in a grid the cells line up.
        ArtCover(coverUrl(item.id), item.title, if (natural) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().aspectRatio(cardShape()), zoom.modifier, align = Alignment.BottomCenter) {
            Row(Modifier.align(Alignment.TopEnd).padding(2.dp)) {
                if (item.media.metadata.explicit) Badge("E")
                if (item.media.metadata.abridged) Badge("A")
                if (item.hasEbook) Badge("📖")
                if (downloaded) Badge("⤓")
                if ((item.numEpisodesIncomplete ?: 0) > 0) Badge("${item.numEpisodesIncomplete}")
                if (item.isMissing || item.isInvalid) Badge("!")
            }
            if (progress != null && (progress.progress > 0 || progress.isFinished))
                CoverProgress(if (progress.isFinished) 1f else progress.progress.toFloat(), Modifier.align(Alignment.BottomStart))
        }
        if (shelf) Box(Modifier.fillMaxWidth().height(8.dp).background(androidx.compose.ui.graphics.Color(0xFF7A5230)))
        Text(item.recentEpisode?.title ?: item.title, Modifier.padding(top = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
        Text(item.author, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun Modifier.combined(onClick: () -> Unit, onLongClick: (() -> Unit)? = null): Modifier =
    combinedClickable(onClick = onClick, onLongClick = onLongClick)

@Composable private fun Badge(text: String) = Surface(Modifier.padding(1.dp), RoundedCornerShape(4.dp), MaterialTheme.colorScheme.secondaryContainer) {
    Text(text, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall)
}

@Composable
fun Row2(title: String, subtitle: String? = null, cover: Any? = null, trailing: @Composable (() -> Unit)? = null, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val zoom = if (cover != null) zoomSource() else null
    ListItem(
        headlineContent = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = subtitle?.let { { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
        leadingContent = cover?.let { { ArtCover(it, "", Modifier.size(64.dp), zoom?.modifier ?: Modifier, corner = 8.dp) } },
        trailingContent = trailing, modifier = Modifier.combined({ zoom?.tap?.invoke(); onClick() }, onLongClick),
    )
}

@Composable
fun BackBar(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    @OptIn(ExperimentalMaterial3Api::class)
    TopAppBar(title = { Text(L(title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = { IconButton(onBack) { Icon(Icons.Filled.ArrowBack, tr("ButtonBack", "Back")) } }, actions = actions)
}

@Composable
fun Confirm(title: String, text: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss, title = { Text(L(title)) }, text = { Text(L(text)) },
    confirmButton = { TextButton({ onDismiss(); onConfirm() }) { Text(L(confirm)) } },
    dismissButton = { TextButton(onDismiss) { Text(tr("ButtonCancel", "Cancel")) } },
)

@Composable
fun TextPrompt(title: String, initial: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(L(title)) }, text = { OutlinedTextField(value, { value = it }, singleLine = true) },
        confirmButton = { TextButton({ onDismiss(); onDone(value.trim()) }, enabled = value.isNotBlank()) { Text(tr("ButtonSave", "Save")) } },
        dismissButton = { TextButton(onDismiss) { Text(tr("ButtonCancel", "Cancel")) } })
}

fun openInBrowser(context: Context, url: String) {
    val uri = Uri.parse(url)
    if (uri.scheme == "http" || uri.scheme == "https") runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
}
