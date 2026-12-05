package org.abs.app.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.*
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.*
import org.abs.app.MainActivity
import org.abs.app.graph
import org.abs.model.ClickAction
import org.abs.model.clickAction

private const val JUMP_BACK = "abs.jumpBack"
private const val JUMP_FORWARD = "abs.jumpForward"
private const val SPEED = "abs.speed"

@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var clicks = 0
    private var clickJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        val controller = graph.player
        // External controls must work in book time, across track files.
        val player = object : ForwardingPlayer(controller.player()) {
            override fun play() = controller.resume()
            override fun seekBack() = controller.jumpBack()
            override fun seekForward() = controller.jumpForward()
            override fun seekToPrevious() = controller.jumpBack()
            override fun seekToNext() = controller.jumpForward()
            override fun getAvailableCommands(): Player.Commands {
                // Next and previous stay available: headphones and car buttons send them, and here they jump.
                val commands = super.getAvailableCommands().buildUpon()
                    .add(Player.COMMAND_SEEK_TO_NEXT).add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM).remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                if (!graph.settings.value.seekOnMediaControls) commands.remove(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                return commands.build()
            }
            override fun isCommandAvailable(command: Int) = availableCommands.contains(command)
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaLibrarySession.Builder(this, player, Callback()).setSessionActivity(open)
            .setMediaButtonPreferences(buttons()).build()
    }

    private fun buttons() = listOf(
        CommandButton.Builder(CommandButton.ICON_SKIP_BACK).setDisplayName("Jump back").setSessionCommand(SessionCommand(JUMP_BACK, Bundle.EMPTY)).setSlots(CommandButton.SLOT_BACK).build(),
        CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD).setDisplayName("Jump forward").setSessionCommand(SessionCommand(JUMP_FORWARD, Bundle.EMPTY)).setSlots(CommandButton.SLOT_FORWARD).build(),
        CommandButton.Builder(CommandButton.ICON_PLAYBACK_SPEED).setDisplayName("Speed").setSessionCommand(SessionCommand(SPEED, Bundle.EMPTY)).build(),
    )

    private inner class Callback : MediaLibrarySession.Callback {
        private val tree by lazy { BrowseTree(graph) }

        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
            listOf(JUMP_BACK, JUMP_FORWARD, SPEED).forEach { commands.add(SessionCommand(it, Bundle.EMPTY)) }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session).setAvailableSessionCommands(commands.build()).build()
        }

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, command: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            val player = graph.player
            when (command.customAction) {
                JUMP_BACK -> player.jumpBack()
                JUMP_FORWARD -> player.jumpForward()
                SPEED -> player.setSpeed(nextSpeed(player.nowPlaying.value?.speed ?: 1f))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onMediaButtonEvent(session: MediaSession, controllerInfo: MediaSession.ControllerInfo, intent: Intent): Boolean {
            @Suppress("DEPRECATION") val event = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
            val jump: (() -> Unit)? = when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD -> graph.player::jumpForward
                KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> graph.player::jumpBack
                else -> null
            }
            if (jump != null) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) jump()
                return true
            }
            if (event.keyCode != KeyEvent.KEYCODE_HEADSETHOOK && event.keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) return false
            if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return true
            clicks++
            clickJob?.cancel()
            clickJob = scope.launch {
                delay(450)
                when (clickAction(clicks)) {
                    ClickAction.PLAY_PAUSE -> graph.player.toggle()
                    ClickAction.JUMP_FORWARD -> graph.player.jumpForward()
                    ClickAction.JUMP_BACK -> graph.player.jumpBack()
                }
                clicks = 0
            }
            return true
        }

        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?) =
            Futures.immediateFuture(LibraryResult.ofItem(tree.root(), params))

        override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int, params: LibraryParams?) =
            scope.future { LibraryResult.ofItemList(tree.page(parentId, page, pageSize), params) }

        override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?) = scope.future {
            session.notifySearchResultChanged(browser, query, tree.search(query).size, params)
            LibraryResult.ofVoid()
        }

        override fun onGetSearchResult(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: LibraryParams?) =
            scope.future { LibraryResult.ofItemList(tree.search(query), params) }

        /** Auto, Assistant and browsers ask to play by id or by spoken query. */
        override fun onSetMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<androidx.media3.common.MediaItem>, startIndex: Int, startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val requested = mediaItems.firstOrNull()
            scope.launch {
                val query = requested?.requestMetadata?.searchQuery
                val id = if (query != null) tree.search(query).firstOrNull()?.mediaId ?: tree.resumeId() else requested?.mediaId
                BrowseTree.parsePlayable(id)?.let { (item, episode) -> graph.player.play(item, episode) }
            }
            // The controller loads the real items itself, so nothing is handed back to the session.
            return Futures.immediateFailedFuture(UnsupportedOperationException("handled by PlayerController"))
        }
    }

    private fun <T> CoroutineScope.future(block: suspend () -> T): ListenableFuture<T> {
        val future = com.google.common.util.concurrent.SettableFuture.create<T>()
        launch { try { future.set(block()) } catch (e: Exception) { future.setException(e) } }
        return future
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (session?.player?.playWhenReady != true) stopSelf()
    }

    override fun onDestroy() {
        graph.player.sync(close = false)
        graph.player.pause()
        session?.release()
        session = null
        scope.cancel()
        super.onDestroy()
    }

    private fun nextSpeed(current: Float) = listOf(1f, 1.25f, 1.5f, 1.75f, 2f).firstOrNull { it > current + 0.01f } ?: 1f
}
