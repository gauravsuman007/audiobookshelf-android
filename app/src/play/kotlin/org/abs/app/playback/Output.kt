package org.abs.app.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.cast.*
import androidx.media3.common.MediaItem
import org.abs.network.withToken
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.cast.MediaQueueItem

/** The receiver can't send our headers, so the token goes in the URL, for the server's own host only. */
@OptIn(UnstableApi::class)
private class TokenConverter(private val server: () -> Pair<String, String?>?) : MediaItemConverter {
    private val base = DefaultMediaItemConverter()
    override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
        val config = mediaItem.localConfiguration ?: return base.toMediaQueueItem(mediaItem)
        val (address, token) = server() ?: return base.toMediaQueueItem(mediaItem)
        val builder = mediaItem.buildUpon()
        if (config.mimeType == null) builder.setMimeType("audio/mpeg")
        if (token != null) builder.setUri(withToken(config.uri.toString(), address, token))
        return base.toMediaQueueItem(builder.build())
    }
    override fun toMediaItem(mediaQueueItem: MediaQueueItem) = base.toMediaItem(mediaQueueItem)
}

@OptIn(UnstableApi::class)
fun outputPlayer(context: Context, local: Player, token: () -> Pair<String, String?>?): Player = runCatching {
    CastPlayer.Builder(context).setLocalPlayer(local)
        .setRemotePlayer(RemoteCastPlayer.Builder(context).setMediaItemConverter(TokenConverter(token)).build())
        .build() as Player
}.getOrDefault(local) // devices without Play Services
