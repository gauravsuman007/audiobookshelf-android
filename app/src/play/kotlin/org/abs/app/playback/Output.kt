package org.abs.app.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.cast.*
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.cast.MediaQueueItem
import org.abs.network.CastTrack
import org.abs.network.castUrl

/** Points the receiver at the session's own track URLs, which need neither headers nor a token. */
@OptIn(UnstableApi::class)
private class SessionTrackConverter(private val server: () -> String?) : MediaItemConverter {
    private val base = DefaultMediaItemConverter()
    override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
        val config = mediaItem.localConfiguration ?: return base.toMediaQueueItem(mediaItem)
        val address = server() ?: return base.toMediaQueueItem(mediaItem)
        val builder = mediaItem.buildUpon()
        if (config.mimeType == null) builder.setMimeType("audio/mpeg")
        builder.setUri(castUrl(config.uri.toString(), address, config.tag as? CastTrack))
        return base.toMediaQueueItem(builder.build())
    }
    override fun toMediaItem(mediaQueueItem: MediaQueueItem) = base.toMediaItem(mediaQueueItem)
}

@OptIn(UnstableApi::class)
fun outputPlayer(context: Context, local: Player, server: () -> String?): Player = runCatching {
    CastPlayer.Builder(context).setLocalPlayer(local)
        .setRemotePlayer(RemoteCastPlayer.Builder(context).setMediaItemConverter(SessionTrackConverter(server)).build())
        .build() as Player
}.getOrDefault(local) // devices without Play Services
