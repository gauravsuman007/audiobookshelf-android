package org.abs.app.data

import io.socket.client.IO
import io.socket.client.Socket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.abs.app.Session
import org.abs.model.MediaProgress
import org.abs.network.AbsJson
import org.json.JSONObject

private val REFRESH_EVENTS = listOf(
    "item_added", "item_updated", "item_removed", "items_added", "items_updated", "library_added", "library_updated", "library_removed",
    "series_removed", "collection_added", "collection_updated", "collection_removed", "playlist_added", "playlist_updated", "playlist_removed",
    "user_updated", "user_online", "user_offline", "task_started", "task_finished", "episode_download_finished", "batch_quickmatch_complete", "backup_applied",
)

class LiveUpdates(private val scope: CoroutineScope, private val connected: MutableStateFlow<Boolean>, private val onChange: () -> Unit, private val log: (String) -> Unit) {
    private var socket: Socket? = null
    private var key: String? = null

    @Synchronized fun connect(session: Session) {
        if (key == session.connection.id && socket != null) return
        disconnect()
        key = session.connection.id
        val base = java.net.URI(session.api.base)
        val options = IO.Options().apply {
            path = base.path.trimEnd('/') + "/socket.io"
            callFactory = session.http
            webSocketFactory = session.http
        }
        val s = runCatching { IO.socket("${base.scheme}://${base.authority}", options) }.getOrElse { log("Socket setup failed: ${it.message}"); return }
        socket = s
        s.on(Socket.EVENT_CONNECT) {
            // Read the token at connect time; it changes when refreshed.
            scope.launch(Dispatchers.IO) { runCatching { session.api.me() }; s.emit("auth", tokenOf(session)) }
        }
        s.on("init") { connected.value = true }
        s.on(Socket.EVENT_DISCONNECT) { connected.value = false }
        s.on("auth_failed") { connected.value = false; log("Socket authentication failed") }
        REFRESH_EVENTS.forEach { event -> s.on(event) { onChange() } }
        listOf("user_item_progress_updated", "user_media_progress_updated").forEach { event ->
            s.on(event) { args ->
                val data = (args.firstOrNull() as? JSONObject)?.optJSONObject("data") ?: return@on
                scope.launch(Dispatchers.IO) { runCatching { session.repo.merge(AbsJson.decodeFromString<MediaProgress>(data.toString())) } }
            }
        }
        s.on("admin_message") { args -> args.firstOrNull()?.let { log("Server message: $it"); org.abs.app.ui.message.value = it.toString() } }
        s.connect()
    }

    var tokenProvider: (Session) -> String = { "" }
    private fun tokenOf(session: Session) = tokenProvider(session)

    @Synchronized fun disconnect() {
        socket?.off(); socket?.disconnect(); socket = null; key = null
        connected.value = false
    }
}
