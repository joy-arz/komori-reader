package app.komori.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only source-proven content paths can survive a delivery-host rotation. Unknown URLs stay exact. */
internal object PageContentIdentity {
    private val manhwaImagePath = Regex("/.+\\.(jpg|jpeg|png|webp|gif|avif|bmp)", RegexOption.IGNORE_CASE)
    private val atsuPagePath = Regex(
        "/static/pages/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+[.](jpg|jpeg|png|webp|gif|avif)",
        RegexOption.IGNORE_CASE,
    )
    private val zapPagePath = Regex("/.+/[0-9]+[.](jpg|jpeg|png|webp|gif|avif)", RegexOption.IGNORE_CASE)
    fun page(source: String, value: String): String {
        val url = value.toHttpUrlOrNull() ?: return value
        if (url.scheme != "https" || url.query != null || url.fragment != null) return value
        return when {
            source == "mangadex" && Regex("/(data|data-saver)/[A-Za-z0-9]+/[^/]+").matches(url.encodedPath) -> url.encodedPath
            source == "nhentai" && Regex("i[0-9]*[.]nhentai[.]net").matches(url.host) &&
                Regex("/galleries/[0-9]+/[0-9]+[.](jpg|jpeg|png|webp|gif|avif)").matches(url.encodedPath) -> "nhentai:${url.encodedPath}"
            source == "manhwa18" && url.host in manhwaComImageHosts && manhwaImagePath.matches(url.encodedPath) ->
                "manhwa18:${url.encodedPath}"
            // Atsumaru publishes AVIF-only pages that previously could not be fetched as WebP.
            // Dropping the extension lets an in-progress chapter resume after that fix.
            source in atsumaruSources && url.host == "cdn.atsu.moe" && atsuPagePath.matches(url.encodedPath) ->
                "atsu:${url.encodedPath.substringBeforeLast('.')}"
            // HentaiZap can move a gallery between numbered image hosts and fix a wrong extension.
            // Dropping host and extension lets an in-progress download resume after that repair.
            source == "zap" && (url.host == "hentaizap.com" || url.host.endsWith(".hentaizap.com")) &&
                zapPagePath.matches(url.encodedPath) -> "zap:${url.encodedPath.substringBeforeLast('.')}"
            else -> value
        }
    }
    fun manifest(source: String, urls: List<String>) = urls.joinToString("\n") { page(source, it) }
    fun legacyCompatible(source: String, old: String, urls: List<String>): Boolean {
        val previous = old.split('\n')
        if (previous.size != urls.size) return false
        // Hash-only legacy MangaDex manifests omitted quality. They cannot prove reuse is safe.
        return previous.zip(urls).all { (before, after) -> page(source, before) == page(source, after) }
    }
}
