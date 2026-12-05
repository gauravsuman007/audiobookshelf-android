package org.abs.network

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Adds the access token to a media URL, but only when it points at the signed-in server. */
fun withToken(url: String, server: String, token: String): String {
    val u = url.toHttpUrlOrNull() ?: return url
    val s = server.toHttpUrlOrNull() ?: return url
    if (u.host != s.host || u.port != s.port || u.scheme != s.scheme) return url
    return u.newBuilder().setQueryParameter("token", token).build().toString()
}
