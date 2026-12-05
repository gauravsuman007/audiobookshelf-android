package org.abs.app.playback

import android.content.Context
import androidx.media3.common.Player

/** No Cast without Play Services: audio always plays on this device. */
fun outputPlayer(context: Context, local: Player, token: () -> Pair<String, String?>?): Player = local
