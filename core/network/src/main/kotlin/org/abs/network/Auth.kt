package org.abs.network

import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

data class Tokens(val access: String?, val refresh: String?)

interface TokenStore {
    fun tokens(): Tokens
    fun update(tokens: Tokens)
    /** The refresh token was rejected; the user must sign in again. */
    fun expired()
}

/**
 * OkHttp client shared by API, images, media and downloads. Credentials and custom headers are only
 * attached to requests for the server's own host, so they never leak to feeds or cover providers.
 */
fun absHttpClient(baseUrl: String, store: TokenStore, customHeaders: Map<String, String>, base: OkHttpClient = OkHttpClient()): OkHttpClient {
    val server = HttpUrlParser.parse(baseUrl)
    val lock = Any()
    fun sameServer(url: HttpUrl) = server != null && url.host == server.host && url.port == server.port && url.scheme == server.scheme

    val headers = Interceptor { chain ->
        val request = chain.request()
        if (!sameServer(request.url)) return@Interceptor chain.proceed(request)
        val builder = request.newBuilder()
        customHeaders.forEach { (k, v) -> builder.header(k, v) }
        val access = store.tokens().access
        if (access != null && request.header("Authorization") == null && !isAuthPath(request.url)) builder.header("Authorization", "Bearer $access")
        chain.proceed(builder.build())
    }

    val authenticator = Authenticator { _, response ->
        val request = response.request
        if (!sameServer(request.url) || isAuthPath(request.url) || response.priorResponse != null) return@Authenticator null
        synchronized(lock) {
            val sent = request.header("Authorization")?.removePrefix("Bearer ")
            val current = store.tokens()
            // Another request may have refreshed while this one waited.
            if (current.access != null && current.access != sent) return@synchronized request.newBuilder().header("Authorization", "Bearer ${current.access}").build()
            val refresh = current.refresh ?: run { store.expired(); return@synchronized null }
            val call = Request.Builder().url(baseUrl.trimEnd('/') + "/auth/refresh")
                .post(ByteArray(0).toRequestBody("application/json".toMediaType()))
                .header("x-refresh-token", refresh)
                .apply { customHeaders.forEach { (k, v) -> header(k, v) } }.build()
            base.newCall(call).execute().use { r ->
                if (r.code == 401 || r.code == 403) { store.expired(); return@synchronized null }
                if (!r.isSuccessful) return@synchronized null // server trouble: keep the session
                val user = AbsJson.parseToJsonElement(r.body.string()).jsonObject["user"]?.jsonObject
                val access = user?.get("accessToken")?.jsonPrimitive?.contentOrNull ?: return@synchronized null
                store.update(Tokens(access, user["refreshToken"]?.jsonPrimitive?.contentOrNull ?: refresh))
                request.newBuilder().header("Authorization", "Bearer $access").build()
            }
        }
    }
    return base.newBuilder().addInterceptor(headers).authenticator(authenticator).build()
}

private object HttpUrlParser { fun parse(url: String) = with(HttpUrl.Companion) { url.toHttpUrlOrNull() } }

private fun isAuthPath(url: HttpUrl) = url.encodedPath.endsWith("/login") || url.encodedPath.endsWith("/auth/refresh")

/** Adds a scheme when missing and strips trailing slashes. Subfolder installs keep their path. */
fun normalizeServerAddress(input: String): String? {
    var s = input.trim().trimEnd('/')
    if (s.isEmpty()) return null
    if (!s.contains("://")) s = "http://$s"
    if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) return null
    return if (HttpUrlParser.parse(s) != null) s else null
}

fun isServerSupported(version: String, minimum: String = "2.26.0"): Boolean {
    fun parts(v: String) = v.removePrefix("v").split('.', '-').take(3).map { it.toIntOrNull() ?: 0 }
    val a = parts(version); val b = parts(minimum)
    for (i in 0..2) { val d = a.getOrElse(i) { 0 } - b[i]; if (d != 0) return d > 0 }
    return true
}

/** OpenID Connect with PKCE, matching the server's mobile flow. */
class OidcRequest(val verifier: String = random(), val state: String = random()) {
    val challenge: String get() = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

    fun authorizeUrl(base: String) = "${base.trimEnd('/')}/auth/openid?client_id=Audiobookshelf-App&redirect_uri=$REDIRECT" +
        "&code_challenge=$challenge&code_challenge_method=S256&response_type=code&state=$state"

    fun callbackUrl(base: String, code: String, returnedState: String): String? =
        if (returnedState != state) null
        else "${base.trimEnd('/')}/auth/openid/callback?state=$state&code=${java.net.URLEncoder.encode(code, "UTF-8")}&code_verifier=$verifier"

    companion object {
        const val REDIRECT = "audiobookshelf://oauth"
        private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        private fun random() = b64(ByteArray(32).also { SecureRandom().nextBytes(it) })
    }
}

/** Removes tokens and server addresses before logs are shown or shared. */
fun maskSecrets(text: String): String = text
    .replace(Regex("eyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+"), "<token>")
    .replace(Regex("(?i)((?:token|password|code_verifier|code)[\"']?\\s*[=:]\\s*[\"']?)[^&\"'\\s,}]+"), "$1<redacted>")
    .replace(Regex("(?i)Bearer\\s+\\S+"), "Bearer <redacted>")
    .replace(Regex("(https?://)[^/\\s\"']+"), "$1<server>")
