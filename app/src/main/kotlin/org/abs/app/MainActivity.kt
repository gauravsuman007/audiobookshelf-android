package org.abs.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.abs.app.ui.AbsApp
import org.abs.app.ui.PendingOidc
import org.abs.app.ui.message

class MainActivity : AppCompatActivity() {
    /** Set by the reader while it wants the volume keys. Returns true when it used the press. */
    var volumeKeys: ((up: Boolean) -> Boolean)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        setContent { AbsApp() }
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        if (intent.action == "org.abs.app.RESUME") lifecycleScope.launch { org.abs.app.playback.resumeLast(this@MainActivity) }
        if (intent.action == android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
            val query = intent.getStringExtra(android.app.SearchManager.QUERY).orEmpty()
            lifecycleScope.launch {
                if (query.isBlank()) return@launch org.abs.app.playback.resumeLast(this@MainActivity)
                val tree = org.abs.app.playback.BrowseTree(graph)
                org.abs.app.playback.BrowseTree.parsePlayable(tree.search(query).firstOrNull()?.mediaId)?.let {
                    org.abs.app.playback.startPlaybackService(this@MainActivity)
                    graph.player.play(it.first, it.second)
                }
            }
        }
        val data = intent.data
        if (data?.scheme == "audiobookshelf" && data.host == "oauth") {
            val code = data.getQueryParameter("code") ?: return
            val state = data.getQueryParameter("state") ?: return
            lifecycleScope.launch {
                try { PendingOidc.finish(graph, code, state); recreate() } catch (e: Exception) { message.value = e.message }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP && volumeKeys?.invoke(true) == true) return true
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && volumeKeys?.invoke(false) == true) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onStop() {
        super.onStop()
        graph.player.sync()
    }
}
