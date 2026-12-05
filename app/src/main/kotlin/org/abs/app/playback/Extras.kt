package org.abs.app.playback

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.launch
import org.abs.app.graph

fun startPlaybackService(context: Context) {
    val future = MediaController.Builder(context.applicationContext, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
    // The session keeps the service alive once playing, so the controller can go.
    future.addListener({ android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ MediaController.releaseFuture(future) }, 5000) }, MoreExecutors.directExecutor())
}

/** Plays whatever the server says was listened to last. */
suspend fun resumeLast(context: Context) {
    val graph = context.graph
    startPlaybackService(context)
    if (graph.player.nowPlaying.value != null) return graph.player.resume()
    BrowseTree.parsePlayable(runCatching { BrowseTree(graph).resumeId() }.getOrNull())?.let { graph.player.play(it.first, it.second) }
}

/** Quick Settings tile: starts or cancels the sleep timer with the default length. */
class SleepTileService : TileService() {
    override fun onStartListening() = refresh()

    override fun onClick() {
        graph.scope.launch {
            val player = graph.player
            if (player.nowPlaying.value != null) {
                if (player.sleep.isRunning) player.cancelSleep() else player.startSleep(graph.settings.value.sleepDefaultMin * 60_000L)
            }
            refresh()
        }
    }

    private fun refresh() {
        val tile = qsTile ?: return
        tile.state = when {
            graph.player.nowPlaying.value == null -> Tile.STATE_UNAVAILABLE
            graph.player.sleep.isRunning -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.updateTile()
    }
}
