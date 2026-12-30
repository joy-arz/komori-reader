package app.komori.data

import java.io.IOException
import java.text.Normalizer
import java.util.Base64
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

val sourceNames =
    linkedMapOf(
        "asura" to "AsuraScans",
        "hive" to "HiveToons",
        "demonic" to "DemonicScans",
        "weeb" to "WeebCentral",
        "atsu" to "Atsumaru",
        "atsuadult" to "Atsumaru 18+",
        "mangadex" to "MangaDex",
        "zap" to "HentaiZap",
        "imhentai" to "ImHentai",
        "nhentai" to "Nhentai",
        "manhwa18" to "Manhwa18.com",
        "manhwa18cc" to "Manhwa18.cc",
        "manhwadesu" to "ManhwaDesu",
        "mangapoi" to "MangaPoi",
        "komikdewasa" to "KomikDewasa",
    )

// Keep MangaDex identity and legacy reader support, but don't offer it as a new source.
val selectableSourceNames = sourceNames.filterKeys { it != "mangadex" }
internal val indonesianSources = setOf("manhwadesu", "mangapoi", "komikdewasa")

fun sourceKey(id: String) = id.substringBefore(':', "mangadex")

fun contextualSearchSort(source: String, query: String, sort: String): String {
    if (source !in setOf("demonic", "manhwa18cc")) return sort
    return if (query.isNotBlank()) {
        if (sort in setOf("Title", "Title (this page)")) "Title (this page)" else "Source order"
    } else when (sort) { "Title (this page)" -> "Title"; "Source order" -> ""; else -> sort }
}

fun sourceReadingLanguage(id: String, global: String, override: String = ""): String = when {
    sourceKey(id) == "mangadex" -> override.ifBlank { global }
    sourceKey(id) in indonesianSources -> "id"
    sourceKey(id) in manhwaSources -> override.ifBlank { if (sourcePath(id).trimEnd('/').endsWith("-raw")) "ko" else "en" }
    else -> "en"
}

fun sourcePageUrl(id: String): String =
    when (sourceKey(id)) {
        "asura", "hive", "atsu", "atsuadult", "manhwadesu", "mangapoi", "komikdewasa" -> sourceOrigins.getValue(sourceKey(id)) + sourcePath(id)
        "demonic" -> "https://demonicscans.org" + sourcePath(id)
        "weeb" -> "https://weebcentral.com" + sourcePath(id)
        "zap" -> "https://hentaizap.com" + sourcePath(id)
        "imhentai" -> "https://imhentai.xxx" + sourcePath(id)
        "nhentai" -> "https://nhentai.net" + sourcePath(id)
        "manhwa18" -> "https://manhwa18.com" + sourcePath(id)
        "manhwa18cc" -> "https://manhwa18.cc" + sourcePath(id)
        else -> "https://mangadex.org/title/$id"
    }

fun sourceName(id: String) = if (sourceKey(id) == "local") "Local" else sourceNames[sourceKey(id)] ?: "Unknown source"

fun sourceOrder(value: String): List<String> {
    val saved = value.split(',').filter { it in sourceNames }
    val order = (scanlationSources.filter { it !in saved } + saved + sourceNames.keys).distinct().toMutableList()
    if ("atsu" !in saved) { order.remove("atsu"); order.add(order.indexOf("weeb") + 1, "atsu") }
    if ("atsuadult" !in saved) { order.remove("atsuadult"); order.add(order.indexOf("atsu") + 1, "atsuadult") }
    return order
}

fun sourceId(source: String, path: String) =
    "$source:" +
        Base64.getUrlEncoder().withoutPadding().encodeToString(path.toByteArray(Charsets.UTF_8))

fun sourcePath(id: String): String =
    String(Base64.getUrlDecoder().decode(id.substringAfter(':')), Charsets.UTF_8)

fun normalizedTitle(title: String): String =
    Normalizer.normalize(title, Normalizer.Form.NFKC).lowercase(Locale.ROOT).filter {
        it.isLetterOrDigit()
    }

fun duplicateTitles(manga: Manga, library: List<Manga>, shelf: List<Shelf>): List<Manga> {
    val saved = shelf.filter { it.saved }.map { it.mangaId }.toSet()
    val name = normalizedTitle(manga.title)
    return library.filter {
        it.id != manga.id &&
            it.id in saved &&
            name.isNotEmpty() &&
            normalizedTitle(it.title) == name
    }
}

data class BrowseFilter(
    val sort: String = "",
    val tags: Set<String> = emptySet(),
    val searchType: String = "Title",
    val facetPath: String = "",
    val language: String = "",
    val category: String = "",
    val status: String = "",
    val ratings: Set<String> = setOf("safe", "suggestive"),
)

data class SourceTag(val id: String, val name: String, val type: String = "tag", val aliases: Set<String> = emptySet())

internal fun selectedBrowseTagIds(source: String, selected: Set<String>, options: List<SourceTag>): Set<String> =
    selected.mapTo(linkedSetOf()) { value ->
        val normalized = if (source in manhwaSources) value.removeSuffix("/") else value
        options.firstOrNull { it.id == normalized }?.id
            ?: options.singleOrNull {
                normalized in it.aliases || source in setOf("asura", "demonic") && it.name.equals(value, true)
            }?.id
            ?: value
    }

val gallerySources = setOf("zap", "imhentai", "nhentai")

fun sourceSearchTypes(key: String): List<String> =
    if (key in gallerySources) listOf("Title", "Tag", "Author", "Parody", "Language", "Category")
    else listOf("Title")

fun sourceBrowseLanguages(key: String): List<SourceTag> = when (key) {
    "mangadex" -> listOf("en" to "English", "ja" to "Japanese", "ko" to "Korean", "zh" to "Chinese", "zh-hk" to "Traditional Chinese", "id" to "Indonesian", "es" to "Spanish", "es-la" to "Latin American Spanish", "fr" to "French", "de" to "German", "pt-br" to "Brazilian Portuguese", "ru" to "Russian", "vi" to "Vietnamese", "th" to "Thai")
    "manhwa18", "manhwa18cc" -> listOf("en" to "English", "ko" to "Korean raw")
    "asura", "hive", "demonic", "weeb", "atsu", "atsuadult" -> listOf("en" to "English")
    "zap", "imhentai" -> listOf("en" to "English", "jp" to "Japanese", "es" to "Spanish",
        "fr" to "French", "kr" to "Korean", "de" to "German", "ru" to "Russian")
    "nhentai" -> listOf("english" to "English", "japanese" to "Japanese", "chinese" to "Chinese")
    else -> emptyList()
}.map { SourceTag(it.first, it.second, "language") }

fun sourceBrowseCategories(key: String): List<SourceTag> = when (key) {
    "atsu", "atsuadult" -> listOf("Manga" to "Manga", "Manwha" to "Manhwa", "Manhua" to "Manhua", "OEL" to "OEL", "Other" to "Other")
    "weeb" -> listOf("Manga" to "Manga", "Manhwa" to "Manhwa", "Manhua" to "Manhua", "OEL" to "OEL")
    "mangadex" -> listOf("ja" to "Japanese origin", "ko" to "Korean origin", "zh" to "Chinese origin")
    "manhwa18" -> listOf("24" to "Manga", "26" to "Manhwa", "57" to "Webtoon", "65" to "Art")
    "manhwa18cc" -> listOf("translated" to "Translated", "raw" to "Raw")
    "zap", "imhentai" -> listOf("m" to "Manga", "d" to "Doujinshi", "w" to "Western",
        "i" to "Image Set", "a" to "Artist CG", "g" to "Game CG")
    "nhentai" -> listOf("manga" to "Manga", "doujinshi" to "Doujinshi", "western" to "Western",
        "imageset" to "Image Set", "artistcg" to "Artist CG", "gamecg" to "Game CG")
    else -> emptyList()
}.map { SourceTag(it.first, it.second, "category") }

/** Older records omit type and remain ordinary tags; no database migration is required. */
fun Manga.metadata(): List<SourceTag> = JSONArray(tagsJson).objects().map {
    SourceTag(it.getString("id"), it.getString("name"), it.optString("type", "tag"))
}

data class BrowsePage(
    val titles: List<Manga>, val hasMore: Boolean,
    val paginationIds: List<String> = titles.map { it.id },
    val incompleteCreatorTitles: List<Manga> = emptyList(),
    val orderingIds: List<String> = (titles + incompleteCreatorTitles).map { it.id },
    val incompleteMetadata: List<Manga> = emptyList(),
    val continuation: BrowseContinuation? = null,
)

/** Opaque to callers; tied to one gallery creator query and its next display page. */
class BrowseContinuation internal constructor(
    internal val facet: String,
    internal val creatorName: String,
    internal val sort: String,
    internal val page: Int,
    internal val native: Int?,
    internal val supplemental: Int?,
)

/** Existing MangaDex UUIDs stay unchanged; other source IDs encode paths safely for local files. */
class Sources(val client: OkHttpClient, apiClient: OkHttpClient = client) {
    val coverRecovery = CoverRecovery(::details)
    private val dex = MangaDex(apiClient)
    private val indonesian = indonesianSources.associateWith { IndonesianComicSource(client, it) }
    private val atsu = atsumaruSources.associateWith { AtsumaruSource(it, client) }
    private val scans = scanlationSources.associateWith { ScanlationSource(it, sourceOrigins.getValue(it), client) }
    private val manhwa = ManhwaSource("manhwa18", "https://manhwa18.com", client)
    private val manhwaCc = ManhwaSource("manhwa18cc", "https://manhwa18.cc", client)
    private fun manhwa(key: String) = if (key == "manhwa18") manhwa else manhwaCc
    private val dexImages = apiClient
    private val dexCompatibility by lazy { apiClient.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).connectionPool(ConnectionPool()).build() }
    @Volatile private var dexImageCompatibilityUntil = 0L
    private val manhwaCompatibility by lazy { client.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).connectionPool(ConnectionPool()).build() }
    @Volatile private var manhwaCompatibilityUntil = 0L

    private fun atsumaruAlternateApplies(error: IOException) =
        error is ImageContentFailure && error.problem == ImageContentProblem.UNREADABLE ||
            error is SourceHttpException && error.status in setOf(404, 410)

    suspend fun transferPage(id: String, url: String, file: java.io.File, progress: (Long, Long) -> Unit = { _, _ -> }) {
        sourceRequest(sourceKey(id), SourceStage.IMAGE) {
        val key = sourceKey(id)
        val request = imageRequest(url, id)
        suspend fun transfer(client: OkHttpClient, request: Request) {
            AtsumaruBulkDownload.pace(key)
            transferImage(client, request, file, progress)
        }
        if (key != "mangadex") {
            val usingManhwaCompatibility = key in manhwaSources && System.nanoTime() < manhwaCompatibilityUntil
            try { transfer(if (usingManhwaCompatibility) manhwaCompatibility else client, request) }
            catch (error: IOException) {
                // A redirect can move image delivery to another host; map the final host that failed.
                val location = (error as? SourceHttpException)?.location ?: request.url
                val alternative = when {
                    // 526 and legacy-CDN 502 are host specific; retry on www or the verified replacement image host.
                    key in manhwaSources && error is SourceHttpException &&
                        (error.status == 526 ||
                            error.status == 502 && location.host in manhwaLegacyImageHosts) ->
                        manhwaImageFallback(location.toString(), key)?.toHttpUrlOrNull()
                    // Atsumaru publishes only one format for some pages. Retry the sibling only after
                    // the published URL is missing or cannot be decoded on this device.
                    key in atsumaruSources && atsumaruAlternateApplies(error) ->
                        atsumaruImageAlternate(location.toString(), key)?.toHttpUrlOrNull()
                    // Older HentaiZap manifests say PNG while the CDN stores JPEG. Use the sibling
                    // format only after the published image is missing or cannot be decoded.
                    key == "zap" && (error is ImageContentFailure ||
                        error is SourceHttpException && error.status in setOf(404, 410)) ->
                        hentaiZapImageAlternate(location.toString(), key)?.toHttpUrlOrNull()
                    key == "demonic" && location.isHttps && location.port == 443 &&
                        location.host == "cdn.demoniclibs.com" && location.username.isEmpty() && location.password.isEmpty() &&
                        (error is ImageContentFailure || error is SourceHttpException && error.status in setOf(404, 410)) ->
                        location.newBuilder().host("cdn.librarydm.com").build()
                    else -> null
                }
                // Some Manhwa18 image shards answer HTTP/2 requests with 505 while the same URL
                // works over HTTP/1.1. Keep using the compatible protocol for subsequent pages.
                val protocolRetry = alternative == null && key in manhwaSources &&
                    error is SourceHttpException && error.status == 505
                if (alternative == null && !protocolRetry) throw error
                try {
                    if (protocolRetry) {
                        transfer(
                            if (usingManhwaCompatibility) client else manhwaCompatibility,
                            imageRequest(location.toString(), id),
                        )
                        manhwaCompatibilityUntil =
                            if (usingManhwaCompatibility) 0L else System.nanoTime() + java.util.concurrent.TimeUnit.MINUTES.toNanos(15)
                    } else {
                        // Demonic's own reader advertises this exact alternate CDN on image error.
                        transfer(client, imageRequest(alternative.toString(), id))
                    }
                }
                catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                catch (retry: IOException) {
                    if (protocolRetry && usingManhwaCompatibility) manhwaCompatibilityUntil = 0L
                    if (requiresSourceAction(retry) || failureKind(retry) in setOf(FailureKind.RATE_LIMIT, FailureKind.SECURE_CONNECTION, FailureKind.STORAGE))
                        throw retry
                    error.addSuppressed(retry)
                    throw error
                }
            }
            return@sourceRequest
        }
        val usingCompatibility = System.nanoTime() < dexImageCompatibilityUntil
        try { transferImage(if (usingCompatibility) dexCompatibility else dexImages, request, file, progress) }
        catch (e: IOException) {
            if (!isConnectionReset(e)) throw e
            kotlinx.coroutines.delay(500)
            transferImage(if (usingCompatibility) dexImages else dexCompatibility, request, file, progress)
            dexImageCompatibilityUntil = if (usingCompatibility) 0L else System.nanoTime() + java.util.concurrent.TimeUnit.MINUTES.toNanos(15)
        }
        }
    }

    private val demonic = WebSource("demonic", "https://demonicscans.org", client)
    private val weeb = WebSource("weeb", "https://weebcentral.com", client)
    private val zap = WebSource("zap", "https://hentaizap.com", client)
    private val imhentai = WebSource("imhentai", "https://imhentai.xxx", client)
    private val nhentai = WebSource("nhentai", "https://nhentai.net", client)

    fun clearCreatorMetadata() { listOf(demonic, weeb, zap, imhentai, nhentai).forEach { it.clearCreatorMetadata() } }

    private fun web(key: String) =
        when (key) {
            "demonic" -> demonic
            "weeb" -> weeb
            "zap" -> zap
            "imhentai" -> imhentai
            "nhentai" -> nhentai
            else ->
                throw IOException(
                    "This source is no longer available. Choose another source."
                )
        }

    fun sorts(key: String, facetBrowse: Boolean = false): List<String> =
        if (key == "zap" && facetBrowse) listOf("Latest", "Popular") else when (key) {
            "manhwa18" -> listOf("Latest updates", "Recently added", "Views", "Likes", "Title")
            "manhwa18cc" -> listOf("Latest updates", "Recently added", "Popularity", "Rating", "Title")
            "atsu", "atsuadult" -> listOf("Popularity", "Recently added", "Rating", "Title")
            "asura" -> listOf("Latest updates", "Popularity", "Title")
            "hive" -> listOf("Latest updates", "Popularity")
            "demonic" -> listOf("Views", "Recently added", "Title")
            "weeb" ->
                listOf("Popularity", "Subscribers", "Latest Updates", "Recently Added", "Alphabet")
            "mangadex" -> listOf("Popularity", "Rating", "Latest updates", "Title")
            "zap", "imhentai" -> listOf("Latest", "Popular", "Top Rated", "Downloaded")
            "nhentai" -> listOf("Latest", "Popular today", "Popular this week", "Popular this month", "Popular all time")
            else -> emptyList()
        }

    suspend fun browse(
        key: String,
        query: String,
        page: Int,
        filter: BrowseFilter,
        creator: Creator?,
        deferCreatorDetails: Boolean = false,
        continuation: BrowseContinuation? = null,
    ): BrowsePage = sourceRequest(key, SourceStage.CATALOG) {
        if (key == "mangadex")
            dex.browsePage(query, (page - 1) * 30, creator, filter)
        else if (key in indonesianSources) {
            require(creator == null) { "This source does not offer an author catalog." }
            indonesian.getValue(key).browse(query, page, filter)
        }
        else if (key in atsumaruSources) atsu.getValue(key).browse(query, page, filter, creator)
        else if (key in scanlationSources) {
            scans.getValue(key).browse(query, page, filter, creator)
        }
        else if (key in manhwaSources) {
            require(creator == null) { "This source does not expose a verified author catalog. Use title search or genre filters." }
            manhwa(key).browse(query, page, filter)
        }
        else web(key).browse(query, page, filter, creator, deferCreatorDetails, continuation)
    }

    suspend fun retryBrowseMetadata(key: String, titles: List<Manga>, filter: BrowseFilter, query: String = "", creator: Creator? = null): BrowsePage = sourceRequest(key, SourceStage.DETAILS) {
        require(titles.all { sourceKey(it.id) == key }) { "Metadata retry belongs to another source." }
        if (key in manhwaSources) manhwa(key).refineMetadata(BrowsePage(titles, false), filter, query)
        else web(key).refineMetadata(BrowsePage(titles, false), filter, web(key).metadataCreator(query, filter, creator))
    }

    suspend fun tags(key: String): List<SourceTag> = sourceRequest(key, SourceStage.FILTERS) {
        if (key in indonesianSources) emptyList()
        else if (key in atsumaruSources) atsu.getValue(key).tags() else if (key in scanlationSources) scans.getValue(key).tags() else if (key == "mangadex") dex.tags() else if (key in manhwaSources) manhwa(key).tags() else web(key).tags()
    }

    suspend fun details(manga: Manga): Manga = sourceRequest(sourceKey(manga.id), SourceStage.DETAILS) {
        if (sourceKey(manga.id) == "local") manga
        else if (sourceKey(manga.id) == "mangadex") dex.details(manga)
        else if (sourceKey(manga.id) in indonesianSources) indonesian.getValue(sourceKey(manga.id)).details(manga)
        else if (sourceKey(manga.id) in atsumaruSources) atsu.getValue(sourceKey(manga.id)).details(manga)
        else if (sourceKey(manga.id) in scanlationSources) scans.getValue(sourceKey(manga.id)).details(manga)
        else if (sourceKey(manga.id) in manhwaSources) manhwa(sourceKey(manga.id)).details(manga)
        else web(sourceKey(manga.id)).details(manga)
    }

    suspend fun chapters(id: String, language: String) = sourceRequest(sourceKey(id), SourceStage.CHAPTERS) {
        if (sourceKey(id) == "mangadex") dex.chapters(id, language)
        else if (sourceKey(id) in indonesianSources) indonesian.getValue(sourceKey(id)).chapters(id)
        else if (sourceKey(id) in atsumaruSources) atsu.getValue(sourceKey(id)).chapters(id)
        else if (sourceKey(id) in scanlationSources) scans.getValue(sourceKey(id)).chapters(id)
        else if (sourceKey(id) in manhwaSources) manhwa(sourceKey(id)).chapters(id)
        else web(sourceKey(id)).chapters(id)
    }

    suspend fun languages(id: String) = sourceRequest(sourceKey(id), SourceStage.LANGUAGES) {
        if (sourceKey(id) == "mangadex") dex.languages(id) else if (sourceKey(id) in indonesianSources) listOf("id") else if (sourceKey(id) in manhwaSources) listOf("en", "ko") else listOf("en")
    }

    suspend fun pages(id: String, saver: Boolean) = sourceRequest(sourceKey(id), SourceStage.MANIFEST) {
        if (sourceKey(id) == "mangadex") dex.pages(id, saver)
        else if (sourceKey(id) in indonesianSources) indonesian.getValue(sourceKey(id)).pages(id)
        else if (sourceKey(id) in atsumaruSources) atsu.getValue(sourceKey(id)).pages(id)
        else if (sourceKey(id) in scanlationSources) scans.getValue(sourceKey(id)).pages(id)
        else if (sourceKey(id) in manhwaSources) manhwa(sourceKey(id)).pages(id)
        else web(sourceKey(id)).pages(id)
    }

    fun imageRequest(url: String, id: String): Request =
        Request.Builder()
            .url(url)
            .apply {
                sourceKey(id).takeIf { it in sourceOrigins }?.let {
                    tag(SourceRequestContext::class.java, SourceRequestContext(it, image = true))
                }
                if (sourceKey(id) != "mangadex") header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                when (sourceKey(id)) {
                    "mangadex" -> {
                        header("Referer", "https://mangadex.org/")
                        header("User-Agent", "Komori/${app.komori.BuildConfig.VERSION_NAME} (Android reader)")
                    }
                    "asura", "hive", "atsu", "atsuadult", "manhwa18", "manhwa18cc", "manhwadesu", "mangapoi", "komikdewasa" -> header("Referer", "${sourceOrigins[sourceKey(id)]}/")
                    "demonic" -> header("Referer", "https://demonicscans.org/")
                    "weeb" -> header("Referer", "https://weebcentral.com/")
                    "zap" -> header("Referer", "https://hentaizap.com/")
                    "imhentai" -> header("Referer", "https://imhentai.xxx/")
                    "nhentai" -> header("Referer", "https://nhentai.net/")
                }
            }
            .build()
}

class WebSource(
    private val key: String,
    private val base: String,
    private val client: OkHttpClient,
) {
    private val connectionRecovery = SourceConnectionRecovery(client, key)
    private data class CreatorMetadata(val manga: Manga, val checkedAt: Long)
    fun clearCreatorMetadata() { synchronized(creatorMetadata) { creatorMetadata.clear(); deferredCreatorDetails.clear() } }
    private val deferredCreatorDetails = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 256
    }
    private fun creatorDetailDeferred(id: String): Boolean = synchronized(creatorMetadata) {
        val now = System.nanoTime()
        if (creatorMetadata[id]?.let { now - it.checkedAt in 0 until 600_000_000_000L } == true) false
        else deferredCreatorDetails[id]?.let { now - it in 0 until 600_000_000_000L } == true
    }

    private val creatorMetadata = object : LinkedHashMap<String, CreatorMetadata>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CreatorMetadata>?) = size > 256
    }

    private fun rememberCreatorMetadata(manga: Manga): Manga {
        if (JSONArray(manga.creatorsJson).length() > 0) synchronized(creatorMetadata) {
            creatorMetadata[manga.id] = CreatorMetadata(manga, System.nanoTime())
            deferredCreatorDetails.remove(manga.id)
        }
        return manga
    }

    private suspend fun creatorDetails(manga: Manga): Manga {
        val cached = synchronized(creatorMetadata) { creatorMetadata[manga.id] }
        if (cached != null && System.nanoTime() - cached.checkedAt in 0 until 600_000_000_000L) return cached.manga
        return rememberCreatorMetadata(details(manga))
    }

    private val sourceBase = base.toHttpUrl()
    private val galleryRoute = Regex("/(?:gallery|g|view)/(\\d+)(?:/\\d+)?/?")

    private fun sourceOriginMatches(url: HttpUrl): Boolean =
        url.username.isEmpty() && url.password.isEmpty() && url.scheme == sourceBase.scheme &&
            url.port == sourceBase.port && (url.host == sourceBase.host ||
                sourceBase.host in sourceSessionHosts(key) && url.host in sourceSessionHosts(key))

    private suspend fun document(path: String, form: FormBody? = null, galleryPath: String? = null): Document =
        withContext(Dispatchers.IO) {
            val request =
                Request.Builder()
                    .url(base + path)
                    .tag(SourceRequestContext::class.java, SourceRequestContext(key))
                    .header("Referer", "$base/")
                    .apply { if (form != null) post(form) }
                    .build()
            connectionRecovery.read(request) {
                if (it.header("cf-mitigated").equals("challenge", ignoreCase = true) &&
                    sourceOriginMatches(it.request.url)) throw SourceVerificationRequired(key)
                if (!it.isSuccessful)
                    throw httpFailure(it, key)
                val location = it.request.url
                if (galleryPath != null && (!sourceOriginMatches(location) ||
                        location.encodedPath.trimEnd('/') != galleryPath.trimEnd('/')))
                    throw ContentFailure("The source responded with a different gallery or reader page.")
                val body = it.body ?: throw IOException("Empty source response")
                val stream = body.source()
                if (stream.request(4L * 1024 * 1024 + 1))
                    throw IOException("The source returned an unexpectedly large page.")
                val html = stream.readUtf8()
                val doc = Jsoup.parse(html, location.toString())
                if (
                    doc.title().contains("Just a moment", true) ||
                        doc.selectFirst("#cf-error-details") != null
                )
                    throw SourceVerificationRequired(key)
                // Some readers publish a canonical gallery URL rather than a separate
                // numeric manifest ID. When present, it must agree with the request.
                val expected = galleryPath?.let { galleryRoute.matchEntire(it)?.groupValues?.get(1) }
                if (expected != null) {
                    val canonical = doc.selectFirst("link[rel=canonical][href]")?.absUrl("href")?.toHttpUrlOrNull()
                    val declared = canonical?.takeIf(::sourceOriginMatches)?.encodedPath
                        ?.let { galleryRoute.matchEntire(it)?.groupValues?.get(1) }
                    if (declared != null && declared != expected)
                        throw ContentFailure("The source declared a different gallery for this page.")
                }
                doc
            }
        }

    private val genreLock = kotlinx.coroutines.sync.Mutex()
    private var genreDefinitions: Pair<Long, List<SourceTag>>? = null
    suspend fun tags(): List<SourceTag> {
        if (key in setOf("demonic", "weeb")) return genreLock.withLock {
            genreDefinitions?.takeIf { System.nanoTime() - it.first in 0 until 600_000_000_000L }?.let { return@withLock it.second }
            val result = parseSourceTags(document(if (key == "weeb") "/search" else "/advanced.php"))
            if (result.isEmpty()) throw ContentFailure("No source genres returned. Retry or verify the source.")
            genreDefinitions = System.nanoTime() to result
            result
        }
        if (key == "nhentai")
            return document("/tags/").select("a[href^=/tag/]").mapNotNull { a ->
                metadataLink(a, "tag")?.let { SourceTag(it.first, it.second) }
            }.distinctBy { it.id }
        if (key == "zap" || key == "imhentai") return galleryCategories
        if (key == "weeb") return parseSourceTags(document("/search"))
        return parseSourceTags(document("/advanced.php"))
    }

    internal fun parseSourceTags(d: Document): List<SourceTag> = if (key == "weeb")
        d.select("input[id^=tag-][id$=-value]").mapNotNull { input ->
            input.attr("value").trim().takeIf { it.isNotEmpty() }?.let { SourceTag(it, it) }
        }.distinctBy { it.id }
    else d.select("input[name=\"genres[]\"]").mapNotNull {
        val id = it.attr("value"); val name = it.parent()?.text()?.trim().orEmpty()
        if (id.isBlank() || name.isBlank()) null else SourceTag(id, name)
    }.distinctBy { it.id }

    internal fun metadataCreator(query: String, filter: BrowseFilter, creator: Creator? = null): String? {
        if (key != "zap") return null
        creator?.let { return it.id }
        val path = filter.facetPath.ifEmpty {
            if (filter.searchType != "Author" || query.isBlank()) return null
            "$base/".toHttpUrl().newBuilder().addPathSegment("artist")
                .addPathSegment(query.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), "-"))
                .addPathSegment("").build().encodedPath
        }
        return path.takeIf { Regex("/(artist|author)/[^/?#]+/").matches(it) }?.let { sourceId(key, it) }
    }

    internal suspend fun refineMetadata(page: BrowsePage, filter: BrowseFilter, expectedCreator: String? = null): BrowsePage {
        val selected = if (key == "demonic") tags().filter { it.id in filter.tags || filter.tags.any { value -> value.equals(it.name.trim(), true) } } else emptyList()
        if (key == "demonic") require(selected.size == filter.tags.size) { "A selected genre is no longer available. Reset the genre filters." }
        val language = sourceBrowseLanguages(key).find { it.id == filter.language }?.name
        val category = sourceBrowseCategories(key).find { it.id == filter.category }?.name
        val refined = refineCatalog(page.copy(incompleteCreatorTitles = emptyList()), { if (key in setOf("zap", "imhentai")) creatorDetails(it) else details(it) }) { title ->
            if (expectedCreator != null) {
                val creators = JSONArray(title.creatorsJson).objects()
                require(creators.isNotEmpty()) { "Author metadata is unavailable." }
                if (creators.none { it.optString("id") == expectedCreator }) return@refineCatalog false
            }
            val metadata = title.metadata()
            selected.all { genre -> metadata.any { it.name.equals(genre.name.trim(), true) } } &&
                (language == null || metadata.any { it.type == "language" && it.name.equals(language, true) }) &&
                (category == null || metadata.any { it.type == "category" && it.name.equals(category, true) })
        }
        return refined.copy(incompleteMetadata = (refined.incompleteMetadata + page.incompleteCreatorTitles + page.incompleteMetadata).distinctBy { it.id })
    }

    suspend fun browse(
        query: String, page: Int, filter: BrowseFilter, creator: Creator? = null, deferCreatorDetails: Boolean = false,
        continuation: BrowseContinuation? = null,
    ): BrowsePage {
        if (key == "demonic" && query.isBlank() && filter.tags.any { !it.matches(Regex("\\d+")) }) {
            val available = tags()
            val ids = filter.tags.map { value ->
                available.firstOrNull { it.id == value || it.name.trim().equals(value, true) }?.id
                    ?: throw IllegalArgumentException("A selected genre is no longer available. Reset the genre filters.")
            }.toSet()
            return browse(query, page, filter.copy(tags = ids), creator)
        }
        if (key == "demonic" && query.isNotBlank() && filter.tags.isNotEmpty()) {
            val native = browse(query, page, filter.copy(tags = emptySet()), creator)
            if (native.titles.isEmpty()) return native
            return refineMetadata(native, filter)
        }
        if (key in gallerySources) {
            require(filter.searchType in sourceSearchTypes(key)) { "Unsupported search type." }
            require(filter.language.isEmpty() || sourceBrowseLanguages(key).any { it.id == filter.language }) {
                "Unsupported language for ${sourceNames[key]}."
            }
            require(filter.category.isEmpty() || sourceBrowseCategories(key).any { it.id == filter.category }) {
                "Unsupported category for ${sourceNames[key]}."
            }
            val facet = when {
                creator != null -> {
                    require(sourceKey(creator.id) == key) { "Creator belongs to another source." }
                    sourcePath(creator.id)
                }
                filter.facetPath.isNotEmpty() -> filter.facetPath
                query.isNotBlank() && filter.searchType != "Title" -> {
                    val type = if (filter.searchType == "Author") "artist" else filter.searchType.lowercase(Locale.ROOT)
                    var slug = query.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), "-")
                    if (key == "nhentai" && type == "category")
                        slug = sourceBrowseCategories(key).firstOrNull { it.name.equals(query.trim(), true) }?.id ?: slug
                    "$base/".toHttpUrl().newBuilder().addPathSegment(type)
                        .addPathSegment(slug).addPathSegment("").build().encodedPath
                }
                else -> ""
            }
            if (facet.isNotEmpty()) {
                require(Regex("/(?:artist|author|tag|parody|language|category)/[^/?#]+/").matches(facet)) {
                    "Invalid metadata path."
                }
                if (key in setOf("zap", "imhentai") && (filter.language.isNotEmpty() || filter.category.isNotEmpty())) {
                    val native = browse(query, page, filter.copy(language = "", category = ""), creator,
                        deferCreatorDetails = true, continuation = continuation)
                    // The Authors catalog owns enrichment and retries. Keep its raw
                    // cursor and ownership candidates intact for local filtering.
                    if (creator != null && deferCreatorDetails) return native
                    return refineMetadata(native, filter, metadataCreator(query, filter, creator))
                }
                if (key == "nhentai" &&
                    (filter.language.isNotEmpty() || filter.category.isNotEmpty() || filter.tags.isNotEmpty())) {
                    return browseNhentai("", page, filter, facet)
                }
                require(filter.language.isEmpty() && filter.category.isEmpty()) {
                    "${sourceNames[key]} does not combine metadata browsing with language/category filters. Clear them first."
                }
                val path = if (key == "zap") {
                    require(filter.sort in listOf("", "Latest", "Popular")) {
                        "HentaiZap metadata browsing supports Latest or Popular."
                    }
                    facet + if (filter.sort == "Popular") "popular/" else ""
                } else facet
                val zapCreator = key == "zap" && (facet.startsWith("/artist/") || facet.startsWith("/author/"))
                suspend fun native(nativePage: Int): BrowsePage {
                    val url = "$base$path".toHttpUrl().newBuilder().addQueryParameter("page", nativePage.toString())
                    if (key != "zap") addGallerySort(url, filter.sort)
                    return try {
                        val d = document(url.build().toString().removePrefix(base))
                        BrowsePage(parseBrowse(d), if (key == "nhentai") nhentaiHasNext(d, nativePage) else hasNext(d, nativePage))
                    } catch (failure: SourceHttpException) {
                        if (zapCreator && failure.status == 404) BrowsePage(emptyList(), false) else throw failure
                    }
                }
                if (zapCreator) {
                    val name = creator?.name ?: query.takeIf { filter.searchType == "Author" && it.isNotBlank() }
                        ?: "$base$facet".toHttpUrl().pathSegments[1].replace('-', ' ')
                    val streams = continuation ?: BrowseContinuation(facet, name, filter.sort, page, page, page)
                    require(streams.facet == facet && streams.creatorName == name && streams.sort == filter.sort && streams.page == page) {
                        "Continuation belongs to another creator browse."
                    }
                    return supplementZapCreator(streams.native?.let { native(it) } ?: BrowsePage(emptyList(), false),
                        streams, filter, deferCreatorDetails)
                }
                return native(page)
            }
        }
        if (key == "nhentai") return browseNhentai(query, page, filter)
        if (key == "zap" || key == "imhentai") return browseGallery(query, page, filter)
        val doc =
            if (key == "demonic") {
                if (query.isNotBlank()) {
                    if (filter.tags.isNotEmpty())
                        throw IOException(
                            "DemonicScans supports title search or genre browsing separately. Clear the title to browse tags."
                        )
                    if (page > 1) return BrowsePage(emptyList(), false)
                    document("/search.php?manga=" + java.net.URLEncoder.encode(query, "UTF-8"))
                } else {
                    val form =
                        FormBody.Builder()
                            .add("status", "all")
                            .add("submit", "Search")
                            .add(
                                "orderby",
                                when (filter.sort) {
                                    "Recently added" -> "ID DESC"
                                    "Title" -> "NAME ASC"
                                    else -> "VIEWS DESC"
                                },
                            )
                    filter.tags.forEach { form.add("genres[]", it) }
                    document("/advanced.php?list=$page", form.build())
                }
            } else {
                val url =
                    "$base/search/data"
                        .toHttpUrl()
                        .newBuilder()
                        .addQueryParameter("text", query)
                        .addQueryParameter("limit", "30")
                        .addQueryParameter("offset", ((page - 1) * 30).toString())
                        .addQueryParameter("display_mode", "Full Display")
                        .addQueryParameter("sort", filter.sort.ifEmpty { "Popularity" })
                        .addQueryParameter(
                            "order",
                            if (filter.sort == "Alphabet") "Ascending" else "Descending",
                        )
                        .addQueryParameter("adult", "False")
                filter.tags.forEach { url.addQueryParameter("included_tag", it) }
                if (filter.category.isNotBlank()) {
                    require(sourceBrowseCategories(key).any { it.id == filter.category })
                    url.addQueryParameter("included_type", filter.category)
                }
                if (filter.status.isNotBlank()) url.addQueryParameter("included_status", when (filter.status) {
                    "ongoing" -> "Ongoing"; "completed" -> "Complete"; "hiatus" -> "Hiatus"; "cancelled" -> "Canceled"
                    else -> throw IllegalArgumentException("Unsupported publication status.")
                })
                document(url.build().toString().removePrefix(base))
            }
        val titles = parseBrowse(doc).let { rows ->
            if (key == "demonic" && query.isNotBlank() && filter.sort == "Title (this page)") rows.sortedBy { it.title.lowercase(Locale.ROOT) }
            else rows
        }
        return BrowsePage(
            titles,
            if (key == "demonic")
                query.isBlank() &&
                    doc.select("a[href*=list=]").any { it.text().trim().equals("Next", true) }
            else weebHasNext(doc, page),
        )
    }

    private fun weebHasNext(doc: Document, page: Int): Boolean =
        doc.select("[hx-get], a[rel=next][href]").any { element ->
            val attr = if (element.hasAttr("hx-get")) "hx-get" else "href"
            val target = element.absUrl(attr).toHttpUrlOrNull() ?: return@any false
            val offset = target.queryParameter("offset")?.toLongOrNull()
                ?: element.attr("hx-vals").takeIf { it.startsWith("{") }
                    ?.let { runCatching { JSONObject(it).optString("offset").toLongOrNull() }.getOrNull() }
            sourceOriginMatches(target) && target.encodedPath == "/search/data" && offset == page.toLong() * 30
        }

    private suspend fun browseNhentai(
        query: String, page: Int, filter: BrowseFilter, facet: String = "",
    ): BrowsePage {
        fun term(type: String, value: String): String =
            type + ":\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        val terms = mutableListOf<String>()
        if (query.isNotBlank()) terms += query
        if (facet.isNotEmpty()) {
            val segments = "$base$facet".toHttpUrl().pathSegments
            terms += term(segments[0], segments[1].replace('-', ' '))
        }
        filter.tags.forEach { path ->
            require(Regex("/tag/[^/?#]+/").matches(path)) { "Invalid Nhentai tag path." }
            terms += term("tag", "$base$path".toHttpUrl().pathSegments[1].replace('-', ' '))
        }
        if (filter.language.isNotEmpty()) terms += term("language", filter.language)
        if (filter.category.isNotEmpty()) terms += term("category", filter.category)
        val url = "$base${if (terms.isEmpty()) "/" else "/search/"}".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
        if (terms.isNotEmpty()) url.addQueryParameter("q", terms.joinToString(" "))
        addGallerySort(url, filter.sort)
        val d = document(url.build().toString().removePrefix(base))
        val titles = parseBrowse(d)
        if (page == 1 && titles.isEmpty() && terms.isEmpty())
            throw ContentFailure("Nhentai responded, but its catalog could not be read.")
        return BrowsePage(titles, nhentaiHasNext(d, page))
    }

    private fun nhentaiHasNext(doc: Document, page: Int): Boolean {
        val listing = doc.location().toHttpUrlOrNull() ?: return false
        return doc.select("a[rel=next][href], .pagination a[href]").any { link ->
            if (link.closest(".disabled, [aria-disabled=true]") != null) return@any false
            val url = link.absUrl("href").toHttpUrlOrNull() ?: return@any false
            sourceOriginMatches(url) && url.encodedPath.trimEnd('/') == listing.encodedPath.trimEnd('/') &&
                url.queryParameter("page")?.toLongOrNull() == page.toLong() + 1
        }
    }

    private fun nhentaiCover(img: org.jsoup.nodes.Element?): String? =
        listOf("data-src", "data-lazy-src", "src").firstNotNullOfOrNull { attr ->
            img?.absUrl(attr)?.toHttpUrlOrNull()?.takeIf(::isSecureSourceOrigin)?.toString()
        }

    fun parseBrowse(doc: Document): List<Manga> {
        if (key == "nhentai")
            return doc.select(".gallery > a.cover[href]").mapNotNull { link ->
                val gallery = link.absUrl("href").toHttpUrlOrNull()?.takeIf(::sourceOriginMatches)
                    ?: return@mapNotNull null
                val path = gallery.encodedPath.trimEnd('/') + "/"
                val title = link.selectFirst(".caption")?.text().orEmpty()
                val cover = nhentaiCover(link.selectFirst("img")).orEmpty()
                if (!Regex("/g/\\d+/").matches(path) || title.isBlank()) null
                else Manga(sourceId(key, path), title, "", cover,
                    tagsJson = coverLanguageTags(link.parent()?.classNames().orEmpty()
                        .filter { it.startsWith("lang-") }.mapNotNull { coverLanguage(it.removePrefix("lang-")) }))
            }.distinctBy { it.id }
        if (key == "zap" || key == "imhentai") return parseGalleryBrowse(doc)
        return doc.select(
                if (key == "demonic") "a[href^=/manga/]:has(img)"
                else
                    "article section a[href*=/series/]:has(img), article section a[href*=/series/]:has(source)"
            )
            .mapNotNull { a ->
                val img = a.selectFirst("img")
                val title =
                    if (key == "demonic")
                        a.attr("title")
                            .ifBlank { img?.attr("alt").orEmpty() }
                            .ifBlank { a.selectFirst(".seach-right > div")?.text().orEmpty() }
                    else
                        a.selectFirst("div:not([class]):last-child")?.text().orEmpty().ifBlank {
                            img?.attr("alt").orEmpty()
                        }
                if (title.isBlank()) null
                else
                    Manga(
                        sourceId(key, a.attr("abs:href").removePrefix(base)),
                        title,
                        "",
                        img?.absUrl("src").orEmpty().ifBlank {
                            a.selectFirst("source")?.absUrl("srcset").orEmpty().substringBefore(' ')
                        },
                    )
            }
            .distinctBy { it.id }
    }

    private suspend fun supplementZapCreator(native: BrowsePage, streams: BrowseContinuation, filter: BrowseFilter, deferFailures: Boolean): BrowsePage {
        val search = streams.supplemental?.let {
            browseGallery(streams.creatorName, it, filter.copy(searchType = "Title", tags = emptySet(), facetPath = ""))
        } ?: BrowsePage(emptyList(), false)
        val nativeIds = native.titles.map { it.id }.toSet()
        val expected = sourceId(key, streams.facet)
        val verified = mutableMapOf<String, Manga>()
        val incomplete = mutableListOf<Manga>()
        for (chunk in search.titles.filter { it.id !in nativeIds }.chunked(2)) {
            val checked = coroutineScope { chunk.map { candidate -> async {
                if (deferFailures && creatorDetailDeferred(candidate.id)) return@async candidate to null
                candidate to try {
                    creatorDetails(candidate).also {
                        if (JSONArray(it.creatorsJson).objects().isEmpty()) throw ContentFailure("Author metadata is unavailable.")
                    }
                } catch (error: kotlinx.coroutines.CancellationException) { throw error }
                catch (error: Exception) {
                    if (deferFailures) synchronized(creatorMetadata) { deferredCreatorDetails[candidate.id] = System.nanoTime() }
                    null
                }
            } }.awaitAll() }
            checked.forEach { (candidate, detail) ->
                if (detail == null) incomplete += candidate
                else if (JSONArray(detail.creatorsJson).objects().any { it.optString("id") == expected }) verified[detail.id] = detail
            }
        }
        val results = (search.titles.mapNotNull { if (it.id in nativeIds) it else verified[it.id] } + native.titles).distinctBy { it.id }
        val ordered = if (filter.sort == "Popular") results else results.sortedByDescending {
            sourcePath(it.id).trim('/').substringAfterLast('/').toLongOrNull() ?: 0
        }
        val included = (ordered + incomplete).map { it.id }.toSet()
        val all = (search.titles + native.titles).distinctBy { it.id }.filter { it.id in included }
        val order = if (filter.sort == "Popular") all else all.sortedByDescending {
            sourcePath(it.id).trim('/').substringAfterLast('/').toLongOrNull() ?: 0
        }
        val more = native.hasMore || search.hasMore
        return BrowsePage(ordered, more, (native.paginationIds + search.paginationIds).distinct(),
            incompleteCreatorTitles = if (deferFailures) incomplete else emptyList(),
            orderingIds = order.map { it.id }, incompleteMetadata = if (deferFailures) emptyList() else incomplete,
            continuation = if (more) BrowseContinuation(streams.facet, streams.creatorName, streams.sort, streams.page + 1,
                native = streams.native?.plus(1)?.takeIf { native.hasMore },
                supplemental = streams.supplemental?.plus(1)?.takeIf { search.hasMore }) else null)
    }

    suspend fun details(manga: Manga): Manga {
        val path = sourcePath(manga.id)
        val result = parseDetails(manga, document(path, galleryPath = path.takeIf { key in gallerySources }))
        return if (key == "zap") rememberCreatorMetadata(result) else result
    }

    fun parseDetails(manga: Manga, d: Document): Manga {
        val metadata = galleryMetadata(d)
        if (key == "nhentai") {
            val description = d.selectFirst("meta[name=description]")?.attr("content").orEmpty()
            val tags = d.select("#tags a[href^=/tag/] .name").eachText()
            return manga.copy(
                creatorsJson = metadata.first,
                tagsJson = metadata.second,
                title = d.selectFirst("#info h1.title")?.text()?.ifBlank { manga.title } ?: manga.title,
                cover = nhentaiCover(d.selectFirst("#cover img")) ?: manga.cover,
                description = listOf(description, tags.takeIf { it.isNotEmpty() }?.joinToString(prefix = "Tags: "))
                    .filterNotNull().filter { it.isNotBlank() }.joinToString("\n\n").ifBlank { manga.description },
            )
        }
        if (key == "zap" || key == "imhentai") {
            val cover = d.selectFirst(if (key == "zap") ".hz-gallery-cover img" else ".left_cover img")
            return manga.copy(
                creatorsJson = metadata.first,
                tagsJson = metadata.second,
                title = d.selectFirst(if (key == "zap") "#gallery-title" else ".right_details h1")
                    ?.text()?.ifBlank { manga.title } ?: manga.title,
                description = d.selectFirst("meta[name=description]")?.attr("content")
                    ?.ifBlank { manga.description } ?: manga.description,
                cover = cover?.let { it.absUrl(if (it.hasAttr("data-src")) "data-src" else "src") }
                    ?.ifBlank { manga.cover } ?: manga.cover,
            )
        }
        val description =
            if (key == "demonic") d.selectFirst(".genres-list ~ .white-font")?.text()
            else d.selectFirst("li:has(strong:contains(Description)) > p")?.text()
        val tags = if (key == "demonic") d.select(".genres-list li").map { element ->
            val name = element.text().trim()
            val id = element.selectFirst("a[href]")?.absUrl("href")?.toHttpUrlOrNull()?.queryParameter("genres[]") ?: name
            SourceTag(id, name)
        } else d.select("li:has(strong) a[href]").mapNotNull { a ->
            val url = a.absUrl("href").toHttpUrlOrNull()?.takeIf { it.host == base.toHttpUrl().host } ?: return@mapNotNull null
            when {
                url.queryParameter("included_tag") != null -> SourceTag(url.queryParameter("included_tag")!!, a.text().trim())
                url.queryParameter("included_type") != null -> SourceTag(url.queryParameter("included_type")!!, a.text().trim(), "category")
                else -> null
            }
        }
        val genres = JSONArray((manga.metadata().filter { it.type !in setOf("tag", "category") } + tags + SourceTag("en", "English", "language")).filter { it.id.isNotBlank() && it.name.isNotBlank() }
            .distinctBy { it.type to it.id }.map { JSONObject().put("id", it.id).put("name", it.name).put("type", it.type) }).toString()
        val status = if (key == "weeb") d.selectFirst("a[href*=included_status]")?.text()?.lowercase(Locale.ROOT) else null
        return manga.copy(description = description ?: manga.description, tagsJson = genres, status = status ?: manga.status)
    }

    private fun metadataLink(a: org.jsoup.nodes.Element, type: String): Pair<String, String>? {
        val url = a.absUrl("href").toHttpUrlOrNull() ?: return null
        if (url.host != base.toHttpUrl().host ||
            !Regex("/$type/[^/?#]+/").matches(url.encodedPath)) return null
        val label = a.clone().apply { select(".count, .badge, .hz-gallery-tag__count, .hz-gallery-tag__split").remove() }
        val name = (a.selectFirst(".name, .hz-gallery-tag__name")?.text() ?: label.text())
            .replace(Regex("\\s+\\(\\d[\\d,.]*\\)$"), "").trim()
        return if (name.isBlank()) null else url.encodedPath to name
    }

    private fun galleryMetadata(d: Document): Pair<String, String> {
        val creators = JSONArray()
        val tags = JSONArray()
        val seen = mutableSetOf<String>()
        val metadata = if (key == "zap") {
            (d.selectFirst(".hz-gallery-metadata") ?: d.selectFirst(".hz-gallery-details")
                ?: d.selectFirst(".hz-gallery-overview") ?: d).clone().apply {
                select("header, footer, nav, aside, .hz-gallery-results, .hz-popular, .hz-home-ranking, .related-galleries, .hz-gallery-related").remove()
            }
        } else d
        val selector = when (key) {
            "nhentai" -> "#tags a[href]"
            "zap" -> "a[href]"
            else -> ".right_details a[href]"
        }
        metadata.select(selector).forEach { a ->
            for (type in listOf("artist", "author", "tag", "parody", "language", "category")) {
                val (path, name) = metadataLink(a, type) ?: continue
                if (!seen.add(path)) continue
                if (type !in listOf("artist", "author"))
                    tags.put(JSONObject().put("id", path).put("name", name).put("type", type))
                else creators.put(JSONObject().put("id", sourceId(key, path))
                    .put("name", name).put("role", type))
            }
        }
        return creators.toString() to tags.toString()
    }

    private fun addGallerySort(url: HttpUrl.Builder, sort: String) {
        if (key == "nhentai") {
            val value = when (sort) {
                "Popular today" -> "popular-today"
                "Popular this week" -> "popular-week"
                "Popular this month" -> "popular-month"
                "Popular all time" -> "popular"
                else -> ""
            }
            if (value.isNotEmpty()) url.addQueryParameter("sort", value)
        } else {
            val value = when (sort) {
                "Popular" -> "pp"
                "Top Rated" -> "tr"
                "Downloaded" -> "dl"
                else -> "lt"
            }
            url.addQueryParameter(value, "1")
        }
    }

    private fun hasNext(d: Document, page: Int): Boolean =
        d.selectFirst("a[rel=next], .pagination a.next[href]") != null ||
            d.select(".pagination a[href]").any {
                it.absUrl("href").toHttpUrlOrNull()?.queryParameter("page")?.toIntOrNull() == page + 1
            }

    suspend fun chapters(id: String): List<Chapter> {
        val path = sourcePath(id)
        if (key in gallerySources) {
            val galleryPrefix = if (key == "nhentai") "g" else "gallery"
            val readerPrefix = if (key == "imhentai") "view" else "g"
            val expected = Regex("/$galleryPrefix/(\\d+)/").matchEntire(path)?.groupValues?.get(1)
                ?: throw ContentFailure("Invalid ${sourceNames[key]} gallery path.")
            val d = document(path, galleryPath = path)
            val link = d.selectFirst(when (key) {
                "nhentai" -> "#cover > a[href]"
                "zap" -> "a.hz-gallery-read"
                else -> ".left_cover > a"
            })
                ?: throw IOException("No reader link returned by ${sourceNames[key]}.")
            val reader = link.absUrl("href").toHttpUrlOrNull()
            val readerPath = "/$readerPrefix/$expected/1/"
            if (reader == null || !sourceOriginMatches(reader) || reader.encodedPath != readerPath)
                throw ContentFailure("Reader link belongs to a different gallery.")
            return listOf(chapter(sourceId(key, readerPath), id, "Full gallery", null))
        }
        val d =
            document(
                if (key == "demonic") path
                else
                    "/series/${path.substringAfter("/series/").substringBefore('/')}/full-chapter-list"
            )
        val links =
            d.select(if (key == "demonic") "a.chplinks" else "div[x-data] > a[href*=/chapters/]")
        if (links.isEmpty())
            throw IOException(
                "No chapter links returned by ${sourceNames[key]}. The source may have changed; your saved list is retained."
            )
        return links
            .map { a ->
                val url = a.absUrl("href")
                val title =
                    if (key == "demonic") a.text()
                    else a.selectFirst("span.flex > span")?.text() ?: a.text()
                val number =
                    if (key == "demonic") url.toHttpUrl().queryParameter("chapter")
                    else
                        Regex(
                                if (key == "weeb") "(?i)(?:chapter|ch\\.|file)\\s*(\\d+(?:\\.\\d+)?)"
                                else "(?i)(?:chapter|ch\\.)\\s*(\\d+(?:\\.\\d+)?)"
                            )
                            .find(title)
                            ?.groupValues
                            ?.get(1)
                chapter(sourceId(key, url.removePrefix(base)), id, title, number)
            }
            .distinctBy { it.id }
    }

    suspend fun pages(id: String): List<String> {
        val path = sourcePath(id)
        if (key in gallerySources) {
            val prefix = if (key == "imhentai") "view" else "g"
            val expected = Regex("/$prefix/(\\d+)/1/").matchEntire(path)?.groupValues?.get(1)
                ?: throw ContentFailure("Invalid ${sourceNames[key]} reader path.")
            val first = document(path, galleryPath = path)
            if (key == "nhentai") return parseNhentaiPages(first, expected)
            if (key == "zap") return parseZapPages(first)
            val total = first.selectFirst("input#pages")?.attr("value")?.toIntOrNull()
                ?.takeIf { it in 1..10000 }
                ?: throw IOException("No valid page count returned by ImHentai.")
            return (1..total).map { page ->
                val pagePath = "/view/$expected/$page/"
                val d = if (page == 1) first else document(pagePath, galleryPath = pagePath)
                val image = d.select("img#gimg.image_$page").singleOrNull()
                    ?: throw IOException("ImHentai did not return reader page $page.")
                d.selectFirst("input#pages")?.let {
                    if (it.attr("value").toIntOrNull() != total)
                        throw ContentFailure("ImHentai changed the declared reader page count.")
                }
                image.httpsReaderImage()
                    ?: throw IOException("No image returned for ImHentai page $page.")
            }
        }
        val d =
            document(
                if (key == "demonic") path
                else "$path/images?is_prev=False&reading_style=long_strip"
            )
        return parsePages(d).ifEmpty {
            throw IOException(
                "No reader images returned by ${sourceNames[key]}. Please retry later."
            )
        }
    }

    fun parsePages(d: Document): List<String> {
        if (key == "nhentai") return parseNhentaiPages(d)
        if (key == "zap") return parseZapPages(d)
        if (key == "imhentai")
            return d.select("img#gimg").mapNotNull { it.httpsReaderImage() }
        val images = d.select(if (key == "demonic") "img.imgholder[alt]" else "section[x-data~=scroll] > img")
        if (key == "demonic") {
            val labels = images.map { demonicPageLabel.matchEntire(it.attr("alt").trim()) }
            if (labels.any { it != null }) {
                val numbered = images.zip(labels).mapNotNull { (image, label) ->
                    if (label == null) return@mapNotNull null
                    val index = label.groupValues[1].toIntOrNull()
                        ?: throw ContentFailure("Invalid page index from DemonicScans.")
                    index to image.httpsIndexedReaderImage()
                }
                val pages = indexedReaderImages(numbered, firstIndex = 1, sourceName = "DemonicScans")
                // Only exact duplicates of known candidates can be ignored. Never use an
                // unnumbered image to fill a gap or assume it does not represent a page.
                val knownUrls = numbered.mapNotNull { it.second }.toHashSet()
                if (images.indices.any { labels[it] == null && images[it].httpsIndexedReaderImage() !in knownUrls })
                    throw ContentFailure("Ambiguous page order from DemonicScans.")
                return pages
            }
        }
        return images.mapNotNull { it.httpsReaderImage() }.distinct()
    }

    private val demonicPageLabel = Regex("chapter\\s+\\S+\\s+page\\s+(\\d+)", RegexOption.IGNORE_CASE)

    private val galleryCategories = listOf(
        SourceTag("m", "Manga"),
        SourceTag("d", "Doujinshi"),
        SourceTag("w", "Western"),
        SourceTag("i", "Image Set"),
        SourceTag("a", "Artist CG"),
        SourceTag("g", "Game CG"),
    )

    private suspend fun browseGallery(query: String, page: Int, filter: BrowseFilter): BrowsePage {
        val url = if (query.isBlank() && filter.tags.isEmpty() && filter.category.isEmpty() && filter.language.isEmpty() &&
            (filter.sort.isEmpty() || filter.sort == "Latest")) {
            "$base/".toHttpUrl().newBuilder().addQueryParameter("page", page.toString())
        } else {
            val builder = "$base/search/".toHttpUrl().newBuilder()
                .addQueryParameter("key", query)
                .addQueryParameter("page", page.toString())
            if (key == "zap") builder.addQueryParameter("filter", "yes")
            val sort = when (filter.sort) {
                "Popular" -> "pp"
                "Top Rated" -> "tr"
                "Downloaded" -> "dl"
                else -> "lt"
            }
            listOf("lt", "pp", "tr", "dl").forEach {
                if (it == sort || key == "imhentai")
                    builder.addQueryParameter(it, if (it == sort) "1" else "0")
            }
            galleryCategories.forEach {
                val selected = if (filter.category.isNotEmpty()) it.id == filter.category
                    else filter.tags.isEmpty() || it.id in filter.tags
                if (selected || key == "imhentai")
                    builder.addQueryParameter(it.id, if (selected) "1" else "0")
            }
            sourceBrowseLanguages(key).forEach {
                val selected = filter.language.isEmpty() || filter.language == it.id
                if (selected || key == "imhentai") builder.addQueryParameter(it.id, if (selected) "1" else "0")
            }
            builder
        }
        val request = url.build()
        val d = document(request.toString().removePrefix(base))
        val more = if (key == "zap") zapHasNextListingPage(d, page)
            else d.select(".pagination li:not(.disabled) a[href]").any {
                it.absUrl("href").toHttpUrlOrNull()?.queryParameter("page")?.toIntOrNull() == page + 1
            }
        return BrowsePage(parseGalleryBrowse(d), more)
    }

    private fun zapHasNextListingPage(doc: Document, page: Int): Boolean {
        val listing = doc.location().toHttpUrlOrNull()?.takeIf(::sourceOriginMatches) ?: return false
        return doc.select("a[rel=next][href], .pagination a[href]").any { link ->
            if (link.closest(".disabled, [aria-disabled=true]") != null) return@any false
            val url = link.absUrl("href").toHttpUrlOrNull() ?: return@any false
            // Use the link as a signal only. The next request is rebuilt from the active filters.
            sourceOriginMatches(url) && url.encodedPath.trimEnd('/') == listing.encodedPath.trimEnd('/') &&
                url.queryParameter("page")?.toLongOrNull() == page.toLong() + 1
        }
    }

    private fun parseGalleryBrowse(d: Document): List<Manga> =
        d.select(if (key == "zap") ".hz-gallery-results article.hz-gallery-card" else ".galleries .thumb")
            .mapNotNull { card ->
                val link = card.selectFirst(if (key == "zap") ".hz-gallery-card__title a" else ".gallery_title a")
                    ?: return@mapNotNull null
                val img = card.selectFirst(if (key == "zap") ".hz-gallery-card__cover img" else ".inner_thumb img")
                    ?: return@mapNotNull null
                val gallery = link.absUrl("href").toHttpUrlOrNull()?.takeIf(::sourceOriginMatches)
                    ?: return@mapNotNull null
                val path = gallery.encodedPath.removeSuffix("/") + "/"
                if (!Regex("/gallery/\\d+/").matches(path) || link.text().isBlank()) return@mapNotNull null
                val linkedGallery = img.closest("a[href]")?.absUrl("href")?.toHttpUrlOrNull()
                    ?.takeIf { Regex("/gallery/\\d+/?").matches(it.encodedPath) }
                val coverMatches = linkedGallery == null ||
                    sourceOriginMatches(linkedGallery) && linkedGallery.encodedPath.removeSuffix("/") + "/" == path
                val languages = card.select("a[href]").mapNotNull { a ->
                    val url = a.absUrl("href").toHttpUrlOrNull()
                    if (url?.host == base.toHttpUrl().host &&
                        Regex("/language/[^/?#]+/").matches(url.encodedPath))
                        coverLanguage(url.encodedPath.trim('/').substringAfterLast('/'))
                    else null
                }.ifEmpty {
                    card.select("img.thumb_flag, .hz-gallery-card__flag img").mapNotNull { flag ->
                        coverLanguage(flag.attr("alt")) ?: coverLanguage(flag.attr("title"))
                            ?: coverLanguage(flag.attr("src").substringBefore('?').substringAfterLast('/')
                                .substringBeforeLast('.'))
                    }
                }
                Manga(sourceId(key, path), link.text(), "",
                    if (coverMatches) img.absUrl(if (img.hasAttr("data-src")) "data-src" else "src") else "",
                    tagsJson = coverLanguageTags(languages))
            }.distinctBy { it.id }

    private fun parseZapPages(d: Document): List<String> {
        val reader = d.selectFirst("#readerApp[data-reader-image-base][data-reader-total]")
            ?: throw IOException("No page manifest returned by HentaiZap.")
        if (reader.attr("data-reader-locked") == "1")
            throw IOException("HentaiZap requires access verification for this gallery.")
        val total = reader.attr("data-reader-total").toIntOrNull()?.takeIf { it in 1..10000 }
            ?: throw IOException("No valid page count returned by HentaiZap.")
        val json = d.selectFirst("script#readerPagesJson[type=application/json]")?.data()
            ?: throw IOException("No page manifest returned by HentaiZap.")
        val manifest = try { JSONArray(json).objects().sortedBy { it.getInt("page") } }
            catch (e: org.json.JSONException) { throw IOException("Invalid HentaiZap page manifest.", e) }
        if (manifest.size != total || manifest.map { it.optInt("page") } != (1..total).toList())
            throw IOException("Incomplete HentaiZap page manifest.")
        val imageBase = reader.absUrl("data-reader-image-base").trimEnd('/')
        if (!imageBase.startsWith("https://")) throw IOException("Invalid HentaiZap image base.")
        val pages = manifest.map {
            val ext = it.optString("ext")
            if (ext !in listOf("jpg", "jpeg", "png", "webp", "gif", "avif"))
                throw IOException("Unsupported HentaiZap image extension.")
            "$imageBase/${it.getInt("page")}.$ext"
        }
        if (d.selectFirst("img#readerImg")?.absUrl("src") != pages.first())
            throw IOException("HentaiZap image and manifest do not match.")
        return pages
    }

    private fun parseNhentaiPages(d: Document, expected: String? = null): List<String> {
        val back = d.selectFirst(".reader-bar a.go-back[href]")?.absUrl("href")?.toHttpUrlOrNull()
            ?: throw IOException("No gallery identity returned by Nhentai.")
        val galleryId = Regex("/g/(\\d+)/").matchEntire(back.encodedPath)?.groupValues?.get(1)
            ?: throw IOException("Invalid Nhentai gallery identity.")
        if (!sourceOriginMatches(back) || expected != null && galleryId != expected)
            throw ContentFailure("Nhentai gallery identity does not match the requested gallery.")
        val data = d.select("script[type=application/json][data-sveltekit-fetched][data-url]")
            .firstOrNull { it.attr("data-url") == "/api/v2/galleries/$galleryId" }?.data()
            ?: throw IOException("No page manifest returned by Nhentai.")
        try {
            val response = JSONObject(data)
            if (response.optInt("status") != 200) throw IOException("Nhentai page manifest is unavailable.")
            val gallery = JSONObject(response.getString("body"))
            if (gallery.optString("id") != galleryId) throw IOException("Nhentai gallery identity does not match.")
            val total = gallery.optInt("num_pages").takeIf { it in 1..10000 }
                ?: throw IOException("No valid page count returned by Nhentai.")
            val manifest = gallery.getJSONArray("pages").objects().sortedBy { it.getInt("number") }
            if (manifest.size != total || manifest.map { it.getInt("number") } != (1..total).toList())
                throw IOException("Incomplete Nhentai page manifest.")
            val image = d.selectFirst("#image-container img")?.absUrl("src")
                ?.takeIf { it.startsWith("https://") }?.toHttpUrl()
                ?: throw IOException("No reader image returned by Nhentai.")
            if (image.encodedPath != "/" + manifest.first().getString("path"))
                throw IOException("Nhentai image and manifest do not match.")
            val media = gallery.getString("media_id")
            if (!Regex("\\d+").matches(media)) throw IOException("Invalid Nhentai media identity.")
            return manifest.map {
                val path = it.getString("path")
                val number = it.getInt("number")
                if (!Regex("galleries/$media/$number\\.[A-Za-z0-9.]+").matches(path))
                    throw IOException("Invalid Nhentai page path.")
                image.newBuilder().encodedPath("/$path").query(null).fragment(null).build().toString()
            }
        } catch (e: org.json.JSONException) {
            throw IOException("Invalid Nhentai page manifest.", e)
        }
    }

    private fun chapter(id: String, manga: String, title: String, number: String?): Chapter {
        val attributes =
            JSONObject()
                .put("title", title)
                .put("chapter", number)
                .put("translatedLanguage", "en")
                .put("pages", -1)
        val relationships = JSONArray().put(JSONObject().put("type", "manga").put("id", manga))
        return Chapter(
            id,
            manga,
            JSONObject()
                .put("id", id)
                .put("attributes", attributes)
                .put("relationships", relationships)
                .toString(),
        )
    }
}
