package org.abs.app.ui

import android.content.ComponentName
import android.net.Uri
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.navigation.NavHostController
import kotlinx.coroutines.flow.MutableStateFlow
import org.abs.app.Graph
import org.abs.app.playback.PlaybackService
import org.abs.model.*

class Nav(private val controller: NavHostController, private val context: android.content.Context) {
    fun go(route: String) { controller.navigate(route) { launchSingleTop = true } }
    fun tab(route: String) { controller.navigate(route) { popUpTo(controller.graph.startDestinationId); launchSingleTop = true } }
    /** Replaces the current page, for tabs that are each a route. */
    fun swap(route: String) { controller.popBackStack(); controller.navigate(route) }
    fun back() { controller.popBackStack() }
    fun enc(s: String): String = Uri.encode(s)

    private var media: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    /** Binding a controller starts the service that shows the notification and keeps audio alive. */
    fun ensureService() {
        if (media == null) media = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
    }
    fun release() { media?.let(MediaController::releaseFuture); media = null }
}

/** A cellular "ask" question waiting for the user. */
data class CellularPrompt(val forDownload: Boolean, val allow: suspend () -> Unit)
val cellularPrompt = MutableStateFlow<CellularPrompt?>(null)
val message = MutableStateFlow<String?>(null)

suspend fun withCellularCheck(graph: Graph, download: Boolean, block: suspend () -> Unit) {
    val network = graph.network.value
    val settings = graph.settings.value
    when (cellularDecision(network.connected, network.metered, if (download) settings.downloadCellular else settings.streamCellular)) {
        NetworkDecision.ALLOW -> block()
        NetworkDecision.ASK -> cellularPrompt.value = CellularPrompt(download, block)
        NetworkDecision.DENY -> message.value = if (download) "Downloading over cellular is turned off" else "Streaming over cellular is turned off"
        NetworkDecision.OFFLINE -> if (download) message.value = L("No network connection") else block() // local copies still play
    }
}

/** Starts the service, applying the streaming policy only when there is no local copy. */
suspend fun startPlayback(nav: Nav, graph: Graph, itemId: String? = null, episodeId: String? = null, play: suspend () -> Unit) {
    nav.ensureService()
    val scope = graph.session()?.repo?.scope
    val local = itemId != null && scope != null && graph.downloads.local(scope, itemId, episodeId)?.tracks?.isNotEmpty() == true
    if (local) play() else withCellularCheck(graph, false, play)
}
