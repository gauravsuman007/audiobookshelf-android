package org.abs.network

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** What a Cast receiver needs to fetch one track of an open playback session. */
data class CastTrack(val sessionId: String, val index: Int, val transcode: Boolean)

/**
 * The URL a Cast receiver should load for [url]. The receiver can't send our headers, and an
 * access token in the URL expires after an hour, so direct-play tracks of the signed-in server
 * go through the session's public track route instead. HLS transcode URLs need no token.
 * Anything else is returned unchanged.
 */
fun castUrl(url: String, server: String, track: CastTrack?): String {
    if (track == null || track.transcode) return url
    val u = url.toHttpUrlOrNull() ?: return url
    val s = server.toHttpUrlOrNull() ?: return url
    if (u.host != s.host || u.port != s.port || u.scheme != s.scheme) return url
    return s.newBuilder()
        .addPathSegments("public/session")
        .addPathSegment(track.sessionId)
        .addPathSegment("track")
        .addPathSegment(track.index.toString())
        .build().toString()
}
