package app.komori.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Some older HentaiZap galleries publish PNG page paths whose files are actually JPEG. The site's
 * own reader image falls back, so a native download retries the JPEG sibling only after the
 * published PNG is missing or cannot be decoded.
 */
internal fun hentaiZapImageAlternate(url: String, source: String): String? {
    if (source != "zap") return null
    val target = url.toHttpUrlOrNull() ?: return null
    if (!target.isHttps || target.username.isNotEmpty() || target.password.isNotEmpty()) return null
    if (target.host != "hentaizap.com" && !target.host.endsWith(".hentaizap.com")) return null
    val path = target.encodedPath
    if (!Regex("/\\d+\\.png$", RegexOption.IGNORE_CASE).containsMatchIn(path)) return null
    return target.newBuilder().encodedPath(path.dropLast(4) + ".jpg").build().toString()
}
