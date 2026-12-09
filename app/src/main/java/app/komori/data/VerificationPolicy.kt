package app.komori.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val sessionHosts by lazy {
    sourceOrigins.mapValues { (_, origin) ->
        val host = origin.toHttpUrl().host
        setOf(host, "www.$host")
    }
}

fun sourceSessionHosts(key: String): Set<String> = sessionHosts[key].orEmpty()

internal fun isSecureSourceOrigin(url: okhttp3.HttpUrl): Boolean =
    url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty()

fun allowsVerificationNavigation(key: String, url: String, mainFrame: Boolean): Boolean {
    val parsed = url.toHttpUrlOrNull() ?: return false
    val hosts = sourceSessionHosts(key)
    return hosts.isNotEmpty() && isSecureSourceOrigin(parsed) &&
        (parsed.host in hosts || !mainFrame && parsed.host == "challenges.cloudflare.com")
}
