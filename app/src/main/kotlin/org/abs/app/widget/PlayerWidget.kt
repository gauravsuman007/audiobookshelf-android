package org.abs.app.widget

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.*
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.abs.app.MainActivity
import org.abs.app.graph
import org.abs.app.playback.resumeLast

private val KEY = ActionParameters.Key<String>("command")

class PlayerWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val player = withContext(Dispatchers.Main) { context.graph.player }
        provideContent {
            val flow = remember { player.nowPlaying.map { it?.let { n -> Triple(n.title, n.author, n.playing) } }.distinctUntilChanged() }
            val now by flow.collectAsState(null)
            val white = TextStyle(color = ColorProvider(androidx.compose.ui.graphics.Color.White))
            Column(GlanceModifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF1F3D33)).padding(10.dp).clickable(actionStartActivity<MainActivity>())) {
                Text(now?.first ?: "Nothing playing", style = white, maxLines = 1)
                Text(now?.second.orEmpty(), style = white, maxLines = 1)
                Row(GlanceModifier.fillMaxWidth().padding(top = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    listOf("back" to "⏪", "toggle" to if (now?.third == true) "⏸" else "▶", "forward" to "⏩").forEach { (command, label) ->
                        Text(label, GlanceModifier.padding(horizontal = 18.dp, vertical = 6.dp).clickable(actionRunCallback<Command>(actionParametersOf(KEY to command))), white)
                    }
                }
            }
        }
    }
}

class Command : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) = withContext(Dispatchers.Main) {
        val player = context.graph.player
        when (parameters[KEY]) {
            "back" -> player.jumpBack()
            "forward" -> player.jumpForward()
            else -> if (player.nowPlaying.value == null) resumeLast(context) else player.toggle()
        }
        PlayerWidget().update(context, glanceId)
    }
}

class PlayerWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PlayerWidget()
}
