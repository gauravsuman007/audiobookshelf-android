package org.abs.app.ui

import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.abs.app.Graph
import org.abs.app.graph
import org.abs.model.*
import org.abs.network.*
import okhttp3.OkHttpClient
import okhttp3.Request

/** Parses "Name: value" lines into headers, dropping anything OkHttp would reject. */
fun parseHeaders(text: String): Map<String, String> = text.lines().mapNotNull { line ->
    val i = line.indexOf(':')
    if (i <= 0) return@mapNotNull null
    val name = line.substring(0, i).trim()
    val value = line.substring(i + 1).trim()
    if (name.isEmpty() || name.any { it <= ' ' || it >= '\u007f' } || value.any { it < ' ' || it >= '\u007f' }) null else name to value
}.toMap()

fun connectionFrom(address: String, user: User, headers: Map<String, String>, version: String, defaultLibrary: String?) = ServerConnection(
    id = "$address@${user.id}", name = "$address (${user.username})", address = address, userId = user.id, username = user.username,
    accessToken = user.accessToken ?: user.token, refreshToken = user.refreshToken, customHeaders = headers, version = version, lastLibraryId = defaultLibrary,
)

private class NoTokens : TokenStore {
    override fun tokens() = Tokens(null, null)
    override fun update(tokens: Tokens) = Unit
    override fun expired() = Unit
}

private fun anonymousApi(address: String, headers: Map<String, String>, client: OkHttpClient = OkHttpClient()) =
    AbsApi(address, absHttpClient(address, NoTokens(), headers, client))

/** State of an OpenID sign-in while the browser is open. */
object PendingOidc {
    var request: OidcRequest? = null
    var address = ""
    var headers: Map<String, String> = emptyMap()
    var version = ""
    /** Holds the server's session cookie between the two OpenID requests. */
    private val cookies = mutableListOf<okhttp3.Cookie>()
    val client: OkHttpClient = OkHttpClient.Builder().followRedirects(false).cookieJar(object : okhttp3.CookieJar {
        override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<okhttp3.Cookie>) { this@PendingOidc.cookies.addAll(cookies) }
        override fun loadForRequest(url: okhttp3.HttpUrl) = this@PendingOidc.cookies.filter { it.matches(url) }
    }).build()

    /** Asks the server for the identity provider URL. */
    suspend fun begin(address: String, headers: Map<String, String>, version: String): String = withContext(Dispatchers.IO) {
        cookies.clear()
        val r = OidcRequest()
        request = r; this@PendingOidc.address = address; this@PendingOidc.headers = headers; this@PendingOidc.version = version
        val call = Request.Builder().url(r.authorizeUrl(address)).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        client.newCall(call).execute().use { it.header("Location") ?: error("Server did not redirect to the identity provider (HTTP ${it.code})") }
    }

    suspend fun finish(graph: Graph, code: String, state: String) = withContext(Dispatchers.IO) {
        val r = request ?: return@withContext
        val url = r.callbackUrl(address, code, state) ?: error("Sign-in response did not match the request")
        val call = Request.Builder().url(url).header("x-return-tokens", "true").apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        client.newCall(call).execute().use {
            if (!it.isSuccessful) error("Sign-in failed (HTTP ${it.code})")
            val response = AbsJson.decodeFromString<LoginResponse>(it.body.string())
            graph.connections.upsert(connectionFrom(address, response.user, headers, version, response.userDefaultLibraryId))
        }
        request = null
        graph.needsLogin.value = false
    }
}

@Composable
fun ConnectScreen(onConnected: () -> Unit, onDownloads: () -> Unit, onBack: (() -> Unit)?) {
    val context = LocalContext.current
    val graph = context.graph
    val scope = rememberCoroutineScope()
    val connections by graph.connections.flow.collectAsState()
    val network by graph.network.collectAsState()
    var address by remember { mutableStateOf("") }
    var headerText by remember { mutableStateOf("") }
    var showHeaders by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<ServerStatus?>(null) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ServerConnection?>(null) }

    fun attempt(block: suspend () -> Unit) {
        busy = true; error = null
        scope.launch {
            try { block() } catch (e: Exception) {
                error = if (e is ApiException && e.status == 401) "Wrong username or password" else e.message
                graph.log("ERROR", "connect", e.message.orEmpty())
            }
            busy = false
        }
    }

    // The insets are outside the scrolling, so nothing slides under the status bar; on a tablet the form stays narrow.
    Box(Modifier.fillMaxSize().systemBarsPadding().imePadding(), androidx.compose.ui.Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 560.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(8.dp)) {
        if (onBack != null) TextButton(onBack) { Text(tr("ButtonBack", "Back")) }
        Text(L("Audiobookshelf"), style = MaterialTheme.typography.headlineMedium)
        if (!network.connected) Text(tr("MessageNoNetwork", "No network connection"), color = MaterialTheme.colorScheme.error)
        if (connections.list.isNotEmpty()) {
            Text(tr("HeaderSavedServers", "Saved servers"), style = MaterialTheme.typography.titleMedium)
            connections.list.forEach { c ->
                Row2(c.username, c.address, trailing = { IconButton({ deleting = c }) { Icon(Icons.Filled.Delete, tr("ButtonRemove", "Remove")) } }) {
                    if (c.accessToken != null && !(graph.needsLogin.value && c.id == connections.activeId)) {
                        graph.connections.activate(c.id); onConnected()
                    } else {
                        address = c.address; username = c.username; headerText = c.customHeaders.entries.joinToString("\n") { "${it.key}: ${it.value}" }; status = null
                    }
                }
            }
            HorizontalDivider()
        }
        OutlinedTextField(address, { address = it; status = null }, Modifier.fillMaxWidth(), label = { Text(tr("LabelServerAddress", "Server address")) },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        TextButton({ showHeaders = !showHeaders }) { Text(tr("ButtonAddCustomHeader", "Custom headers")) }
        if (showHeaders) OutlinedTextField(headerText, { headerText = it }, Modifier.fillMaxWidth(), label = { Text(L("Name: value")) }, minLines = 3)
        val s = status
        if (s == null) Button({
            attempt {
                val url = normalizeServerAddress(address) ?: error("Invalid server address")
                val result = anonymousApi(url, parseHeaders(headerText)).status()
                if (!isServerSupported(result.serverVersion)) error("Server ${result.serverVersion} is too old. Please update to 2.26.0 or newer.")
                if (!result.isInit) error("This server has not been set up yet.")
                address = url; status = result
            }
        }, enabled = !busy && address.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text(tr("ButtonSubmit", "Connect")) }
        else {
            s.authFormData?.authLoginCustomMessage?.let { Text(it.replace(Regex("<[^>]*>"), "")) }
            if ("local" in s.authMethods) {
                OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth(), label = { Text(tr("LabelUsername", "Username")) }, singleLine = true)
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text(tr("LabelPassword", "Password")) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                Button({
                    attempt {
                        val headers = parseHeaders(headerText)
                        val response = anonymousApi(address, headers).login(username.trim(), password)
                        graph.connections.upsert(connectionFrom(address, response.user, headers, s.serverVersion, response.userDefaultLibraryId))
                        graph.needsLogin.value = false
                        password = ""
                        onConnected()
                    }
                }, enabled = !busy && username.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text(tr("ButtonLogin", "Log in")) }
            }
            if ("openid" in s.authMethods) OutlinedButton({
                attempt {
                    val url = PendingOidc.begin(address, parseHeaders(headerText), s.serverVersion)
                    CustomTabsIntent.Builder().build().launchUrl(context, android.net.Uri.parse(url))
                }
            }, Modifier.fillMaxWidth()) { Text(s.authFormData?.authOpenIDButtonText ?: "Login with OpenID") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        TextButton(onDownloads) { Text(tr("ButtonDownloads", "Downloads")) }
    }
    }
    deleting?.let { c ->
        Confirm(tr("ButtonRemove", "Remove"), c.name, tr("ButtonRemove", "Remove"), { deleting = null }) { graph.connections.remove(c.id) }
    }
}
