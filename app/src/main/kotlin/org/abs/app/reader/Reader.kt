package org.abs.app.reader

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.abs.app.MainActivity
import org.abs.app.downloads.fetchResumable
import org.abs.app.graph
import org.abs.app.ui.*
import org.abs.model.*
import org.abs.network.AbsJson
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Comic archives in RAR form are repacked as ZIP, which the renderer understands. */
fun repackCbr(source: File, target: File) {
    com.github.junrar.Archive(source).use { rar ->
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            rar.fileHeaders.filterNot { it.isDirectory }.sortedBy { it.fileName }.forEach { header ->
                // Entry names are only labels inside the new zip; nothing is written to disk under them.
                zip.putNextEntry(ZipEntry(header.fileName.replace('\\', '/')))
                rar.extractFile(header, zip)
                zip.closeEntry()
            }
        }
    }
}

private const val CSP = "default-src 'self' blob: data:; script-src 'self'; style-src 'self' blob: data: 'unsafe-inline'; connect-src 'self' blob: data:; frame-src blob:; object-src 'none'"
private const val HOST = "appassets.androidplatform.net"

/** The reader page can only load bundled files and the one book. Nothing reaches the network. */
private class LocalOnly(private val loader: WebViewAssetLoader) : WebViewClient() {
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val url = request.url
        if (url.scheme == "blob" || url.scheme == "data") return null
        val response = if (url.host == HOST) loader.shouldInterceptRequest(url) else null
        return (response ?: WebResourceResponse("text/plain", "utf-8", 404, "Blocked", emptyMap(), "".byteInputStream())).apply {
            responseHeaders = (responseHeaders ?: emptyMap()) + ("Content-Security-Policy" to CSP)
        }
    }
    // Pages are rendered in blob: frames; anything that would leave the device is refused.
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
        request.url.scheme != "blob" && request.url.host != HOST
}

private fun mime(path: String) = when (path.substringAfterLast('.')) {
    "js", "mjs" -> "text/javascript"; "html" -> "text/html"; "css" -> "text/css"; "wasm" -> "application/wasm"; else -> "application/octet-stream"
}

private class Book(val file: File, val itemId: String)

private suspend fun prepare(context: android.content.Context, itemId: String, fileIno: String?): Book = withContext(Dispatchers.IO) {
    val graph = context.graph
    val session = graph.session() ?: error("Not signed in")
    val local = graph.downloads.local(session.repo.scope, itemId, null)
    val dir = File(context.cacheDir, "books").apply { mkdirs() }
    var format: String
    var file: File
    if (fileIno == null && local?.ebookPath != null) {
        format = local.ebookFormat?.lowercase() ?: local.ebookPath!!.substringAfterLast('.')
        file = File(dir, "${safeFileName(itemId)}.$format")
        val path = local.ebookPath!!
        val input = if (path.startsWith("content:")) context.contentResolver.openInputStream(Uri.parse(path))!! else File(path).inputStream()
        input.use { i -> file.outputStream().use { i.copyTo(it) } }
    } else {
        val item = session.repo.item(itemId).value
        val chosen = fileIno?.let { ino -> item.libraryFiles.firstOrNull { it.ino == ino } }
        val ino = chosen?.ino ?: item.media.ebookFile?.ino ?: error("No ebook")
        format = chosen?.metadata?.ext?.removePrefix(".")?.lowercase() ?: item.media.ebookFile!!.ebookFormat.lowercase()
        file = File(dir, "${safeFileName(itemId)}-${safeFileName(ino)}.${format.filter(Char::isLetterOrDigit)}")
        if (!file.exists()) fetchResumable(session.http, "${session.api.base}/api/items/$itemId/file/$ino/download", file) {}
    }
    when (ebookKind(format)) {
        EbookKind.UNSUPPORTED -> error("The $format format is not supported")
        EbookKind.CBR -> { val zip = File(file.path.substringBeforeLast('.') + ".cbz"); repackCbr(file, zip); file = zip }
        else -> Unit
    }
    Book(file, itemId)
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ReaderScreen(itemId: String, fileIno: String?, nav: Nav) {
    val context = LocalContext.current
    val graph = context.graph
    val prefs = remember { context.getSharedPreferences("reader", 0) }
    var settings by remember { mutableStateOf(prefs.getString("json", null)?.let { runCatching { AbsJson.decodeFromString<ReaderSettings>(it) }.getOrNull() } ?: ReaderSettings()) }
    var book by remember { mutableStateOf<Book?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var web by remember { mutableStateOf<WebView?>(null) }
    var chrome by remember { mutableStateOf(true) }
    var toc by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var sheet by remember { mutableStateOf<String?>(null) }
    var fraction by remember { mutableDoubleStateOf(0.0) }
    var start by remember { mutableStateOf<MediaProgress?>(null) }

    LaunchedEffect(itemId, fileIno) {
        try {
            start = graph.session()?.repo?.progress(itemId, null)
            book = prepare(context, itemId, fileIno)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = e.message; graph.log("ERROR", "reader", e.message.orEmpty()) }
    }

    fun optionsJson() = buildJsonObject {
        put("theme", settings.theme.name.lowercase()); put("background", settings.theme.background); put("foreground", settings.theme.foreground)
        put("scale", settings.fontScale); put("spacing", settings.lineSpacing); put("serif", settings.serif); put("boldness", settings.boldness)
        put("layout", if (settings.singlePage) "single" else "auto")
    }.toString()

    LaunchedEffect(settings) {
        prefs.edit().putString("json", AbsJson.encodeToString(ReaderSettings.serializer(), settings)).apply()
        web?.evaluateJavascript("window.applyOptions && window.applyOptions(${optionsJson()})", null)
    }

    val view = LocalView.current
    val activity = androidx.activity.compose.LocalActivity.current as? MainActivity
    DisposableEffect(settings.keepScreenOn) { view.keepScreenOn = settings.keepScreenOn; onDispose { view.keepScreenOn = false } }
    DisposableEffect(settings, web) {
        activity?.volumeKeys = { up ->
            val forward = settings.turnsForward(up, graph.player.nowPlaying.value?.playing == true)
            if (forward != null) web?.evaluateJavascript(if (forward) "window.next()" else "window.prev()", null)
            forward != null
        }
        onDispose { activity?.volumeKeys = null }
    }

    Column(Modifier.fillMaxSize()) {
        if (chrome || error != null) BackBar("${(fraction * 100).toInt()}%", nav::back) {
            IconButton({ sheet = "toc" }) { Icon(Icons.Filled.List, L("Table of contents")) }
            IconButton({ sheet = "settings" }) { Icon(Icons.Filled.TextFields, L("Reader settings")) }
        }
        val b = book
        when {
            error != null -> Empty(error!!)
            b == null -> Box(Modifier.fillMaxSize()) { CircularProgressIndicator(Modifier.align(androidx.compose.ui.Alignment.Center)) }
            else -> AndroidView(modifier = Modifier.weight(1f).fillMaxWidth().navigationBarsPadding(), factory = { ctx ->
                val assets = WebViewAssetLoader.Builder()
                    .addPathHandler("/reader/") { path -> runCatching { WebResourceResponse(mime(path), "utf-8", ctx.assets.open("reader/$path")) }.getOrNull() }
                    .addPathHandler("/book/") { _ -> WebResourceResponse("application/octet-stream", null, b.file.inputStream()) }
                    .build()
                WebView(ctx).apply {
                    // Without this the view is wrap_content and CSS percentage heights collapse to zero.
                    layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                    this.settings.javaScriptEnabled = true
                    this.settings.allowFileAccess = false
                    this.settings.allowContentAccess = false
                    webViewClient = LocalOnly(assets)
                    addJavascriptInterface(object {
                        @JavascriptInterface fun options() = optionsJson()
                        @JavascriptInterface fun relocated(location: String, at: Double) {
                            fraction = at
                            graph.scope.launch { runCatching { graph.session()?.repo?.saveEbookProgress(itemId, location, at) } }
                        }
                        @JavascriptInterface fun contents(json: String) {
                            toc = AbsJson.parseToJsonElement(json).jsonArray.mapNotNull {
                                val o = it.jsonObject
                                val href = (o["href"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                                o["label"]!!.jsonPrimitive.content to href
                            }
                        }
                        @JavascriptInterface fun tapped() { post { chrome = !chrome } }
                        @JavascriptInterface fun failed(message: String) { post { error = message } }
                    }, "AbsReader")
                    val at = Uri.encode(start?.ebookLocation.orEmpty())
                    loadUrl("https://$HOST/reader/index.html?name=${Uri.encode(b.file.name)}&at=$at&fraction=${start?.ebookProgress ?: 0.0}")
                    web = this
                }
            }, onRelease = { it.destroy(); web = null })
        }
    }

    when (sheet) {
        "toc" -> Sheet("Table of contents", { sheet = null }) {
            LazyColumn(Modifier.heightIn(max = 480.dp)) { items(toc) { (label, href) ->
                Row2(label) { web?.evaluateJavascript("window.goTo(${JsonPrimitive(href)})", null); sheet = null }
            } }
        }
        "settings" -> Sheet("Reader settings", { sheet = null }) {
            Row { ReaderTheme.entries.forEach { t -> FilterChip(settings.theme == t, { settings = settings.copy(theme = t) }, { Text(t.name.lowercase()) }) } }
            Stepper("Font scale %", settings.fontScale, 10, 50..300) { settings = settings.copy(fontScale = it) }
            Stepper("Line spacing %", (settings.lineSpacing * 100).toInt(), 10, 100..250) { settings = settings.copy(lineSpacing = it / 100f) }
            Stepper("Boldness", settings.boldness, 10, 0..100) { settings = settings.copy(boldness = it) }
            Toggle("Serif font", settings.serif) { settings = settings.copy(serif = it) }
            Toggle("Single page layout", settings.singlePage) { settings = settings.copy(singlePage = it) }
            Toggle("Keep screen awake", settings.keepScreenOn) { settings = settings.copy(keepScreenOn = it) }
            Row { VolumeNav.entries.forEach { v -> FilterChip(settings.volumeNav == v, { settings = settings.copy(volumeNav = v) }, { Text("Volume ${v.name.lowercase()}") }) } }
            Toggle("Volume navigation while audio plays", settings.volumeNavWhilePlaying) { settings = settings.copy(volumeNavWhilePlaying = it) }
        }
    }
}

private val Int.dp get() = androidx.compose.ui.unit.Dp(this.toFloat())
