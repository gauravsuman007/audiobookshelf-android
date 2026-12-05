package org.abs.app

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.abs.app.data.*
import org.abs.model.ServerConnection
import org.abs.network.*
import okhttp3.OkHttpClient

data class NetworkState(val connected: Boolean = true, val metered: Boolean = false)

/** The signed-in server: its HTTP client (shared by API, images, media and downloads) and data. */
class Session(val connection: ServerConnection, val http: OkHttpClient, val repo: Repository) { val api get() = repo.api }

class Graph(private val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings = SettingsStore(context)
    val connections = ConnectionStore(context)
    val database = AbsDatabase.open(context)
    val dao = database.dao()
    private val baseHttp = OkHttpClient()
    val needsLogin = MutableStateFlow(false)
    val network = MutableStateFlow(NetworkState())

    private var current: Session? = null
    val socketConnected = MutableStateFlow(false)
    val socket by lazy {
        LiveUpdates(scope, socketConnected, { org.abs.app.ui.refreshSignal.value++ }, { log("WARN", "socket", it) }).also { live ->
            live.tokenProvider = { s -> connections.value.list.firstOrNull { it.id == s.connection.id }?.accessToken.orEmpty() }
        }
    }
    val downloads = org.abs.app.downloads.Downloads(context, dao)
    val player by lazy { org.abs.app.playback.PlayerController(context, this) }

    /** Session for the active connection, or null when signed out. Tokens are read live. */
    @Synchronized fun session(): Session? {
        val c = connections.value.active ?: return null
        current?.takeIf { it.connection.id == c.id && it.connection.address == c.address && it.connection.customHeaders == c.customHeaders }?.let { return it }
        val store = object : TokenStore {
            override fun tokens() = connections.value.list.firstOrNull { it.id == c.id }.let { Tokens(it?.accessToken, it?.refreshToken) }
            override fun update(tokens: Tokens) = connections.modify(c.id) { it.copy(accessToken = tokens.access, refreshToken = tokens.refresh) }
            override fun expired() { needsLogin.value = true; log("WARN", "auth", "Failed to refresh token; sign in again") }
        }
        val http = absHttpClient(c.address, store, c.customHeaders, baseHttp)
        return Session(c, http, Repository(c.id, AbsApi(c.address, http), dao)).also { current = it }
    }

    /** Optional automation: keep the next books of the current series on the device. */
    suspend fun downloadNext(itemId: String) {
        val s = session() ?: return
        runCatching {
            val item = s.repo.item(itemId).value
            val series = s.repo.series(item.libraryId).value.results.firstOrNull { list -> list.books.any { it.id == itemId } } ?: return
            val books = series.books.map { it.id to it.media.metadata.seriesName?.substringAfterLast('#', "")?.trim() }
            val next = org.abs.model.nextInSeries(books, itemId, settings.value.autoDownloadNext) { false }
            val policy = settings.value.downloadCellular
            if (network.value.metered && policy != org.abs.model.CellularPolicy.ALWAYS) return
            next.filter { s.repo.progress(it, null)?.isFinished != true && dao.download(s.repo.scope, it) == null }
                .forEach { downloads.enqueue(s.repo.scope, s.repo.item(it).value, null, null, policy == org.abs.model.CellularPolicy.ALWAYS) }
        }.onFailure { log("WARN", "download", "Auto download failed: ${it.message}") }
    }

    fun log(level: String, tag: String, message: String) {
        scope.launch(Dispatchers.IO) { dao.addLog(LogRow(level = level, tag = tag, message = maskSecrets(message), at = System.currentTimeMillis())); dao.trimLogs() }
    }

    fun watchNetwork() {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) {
                val wasOffline = !network.value.connected
                network.value = NetworkState(true, !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
                if (wasOffline) scope.launch(Dispatchers.IO) { session()?.repo?.flush() }
            }
            override fun onLost(n: Network) { network.value = NetworkState(false, false) }
        })
        network.value = NetworkState(cm.activeNetwork != null, cm.isActiveNetworkMetered)
    }
}

class App : Application() {
    lateinit var graph: Graph
    override fun onCreate() {
        super.onCreate()
        graph = Graph(this).also { it.watchNetwork() }
    }
}

val Context.graph: Graph get() = (applicationContext as App).graph
