package org.abs.model

import java.util.Base64

/** Rewind applied on resume, scaled by how long playback was paused (same steps as the old app). */
fun autoRewindMs(pausedForMs: Long): Long = when {
    pausedForMs < 10_000 -> 0
    pausedForMs < 60_000 -> 3_000
    pausedForMs < 300_000 -> 10_000
    pausedForMs < 1_800_000 -> 20_000
    else -> 29_500
}

/** Server filter syntax: group.base64(urlencoded value), as the web client sends it. */
fun encodeFilter(group: String, value: String): String {
    val urlEncoded = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    return "$group.${Base64.getEncoder().encodeToString(urlEncoded.toByteArray())}"
}

fun formatClock(totalMs: Long): String {
    val s = totalMs.coerceAtLeast(0) / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** Book length as the official app words it: "8 hr 23 min". */
fun formatLength(seconds: Double): String {
    val minutes = (seconds.coerceAtLeast(0.0) / 60).toLong()
    return when {
        minutes >= 60 -> "${minutes / 60} hr ${minutes % 60} min"
        minutes > 0 -> "$minutes min"
        else -> "${seconds.coerceAtLeast(0.0).toLong()} sec"
    }
}
