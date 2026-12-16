package app.komori.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

val manhwaSources = setOf("manhwa18", "manhwa18cc")

/** Verified Manhwa18.com image hosts; .cc shards are deliberately absent. */
internal val manhwaLegacyImageHosts = setOf("cdn.manhwa18.com", "cdn.manhwa18.net")
internal val manhwaComImageHosts = manhwaLegacyImageHosts + "min.manhwa18.net"

/**
 * Cloudflare 526 means the origin certificate failed validation for this hostname. Both Manhwa18
 * sites also answer on www, so retry there before failing a whole chapter transfer.
 */
internal fun manhwaWwwUrl(url: String): String? {
    val target = url.toHttpUrlOrNull() ?: return null
    if (target.host != "manhwa18.com" && target.host != "manhwa18.cc") return null
    return target.newBuilder().host("www.${target.host}").build().toString()
}

/**
 * Manhwa18.com's retired cdn hosts answer with 526, while the current min host serves the same
 * paths. Numbered .cc image shards are not interchangeable, so no other mapping is attempted.
 */
internal fun manhwaImageFallback(url: String, source: String): String? {
    val target = url.toHttpUrlOrNull() ?: return null
    if (!target.isHttps || target.username.isNotEmpty() || target.password.isNotEmpty()) return null
    if (source == "manhwa18" && target.host in manhwaLegacyImageHosts)
        return target.newBuilder().host("min.manhwa18.net").build().toString()
    return manhwaWwwUrl(url)
}

class ManhwaSource(private val key: String, private val base: String, private val client: OkHttpClient) {
    private val com = key == "manhwa18"
    private val titlePath = if (com) "manga" else "webtoon"
    private val origin = base.toHttpUrl()
    private val numericGenre = Regex("[0-9]+")
    private val genreRoute = Regex("""/${if (com) "genre" else "webtoon-genre"}/[^/?#\\]+/?""")
    private fun genrePath(value: String): String? = value.takeIf(genreRoute::matches)?.removeSuffix("/")?.takeIf {
        origin.newBuilder().encodedPath(it).build().encodedPath == it
    }
    private fun ccGenres(values: Set<String>) = values.mapTo(linkedSetOf()) {
        requireNotNull(genrePath(it)) { "Invalid Manhwa18.cc genre." }
    }
    private fun comTag(id: String, name: String, route: String? = null): SourceTag {
        val nameRoute = "/genre/${name.lowercase(java.util.Locale.ROOT).replace(Regex("\\s+"), "-")}"
        return SourceTag(id, name, aliases = setOfNotNull(route, genrePath(nameRoute)))
    }
    private fun approved(url: okhttp3.HttpUrl): Boolean =
        url.scheme == origin.scheme && url.port == origin.port && url.username.isEmpty() && url.password.isEmpty() &&
            (url.host == origin.host || origin.host in sourceSessionHosts(key) && url.host in sourceSessionHosts(key))
    @Volatile private var knownGenres = comGenres
    private val compatibility by lazy {
        client.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).connectionPool(ConnectionPool()).build()
    }
    @Volatile private var compatibilityUntil = 0L
    private suspend fun document(path: String): Document = withContext(Dispatchers.IO) {
        require(path.startsWith('/') && !path.startsWith("//"))
        val target = base + path
        suspend fun fetch(url: String, callClient: OkHttpClient = client): Document {
            val request = Request.Builder().url(url).header("Referer", "$base/")
                .tag(SourceRequestContext::class.java, SourceRequestContext(key)).build()
            return callClient.newCall(request).readResponse { response ->
                if (!response.isSuccessful) throw httpFailure(response, key)
                if (response.header("cf-mitigated") == "challenge") throw SourceVerificationRequired(key)
                val location = response.request.url
                if (!approved(location)) throw ContentFailure("Unexpected ${sourceNames[key]} response origin.")
                val body = response.body?.source() ?: throw IOException("Empty source response")
                if (body.request(4L * 1024 * 1024 + 1)) throw ContentFailure("Source page exceeds 4 MB.")
                Jsoup.parse(body.readUtf8(), location.toString()).also {
                    if (it.title().contains("Just a moment", true) || it.selectFirst("#cf-error-details") != null)
                        throw SourceVerificationRequired(key)
                }
            }
        }
        val usingCompatibility = System.nanoTime() < compatibilityUntil
        try {
            fetch(target, if (usingCompatibility) compatibility else client)
        } catch (error: SourceHttpException) {
            if (error.status == 505) {
                // Cloudflare occasionally rejects HTTP/2 for these hosts while HTTP/1.1 works.
                try {
                    fetch(target, if (usingCompatibility) client else compatibility).also {
                        compatibilityUntil =
                            if (usingCompatibility) 0L else System.nanoTime() + TimeUnit.MINUTES.toNanos(15)
                    }
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (retry: Exception) {
                    if (usingCompatibility) compatibilityUntil = 0L
                    throw preferredFailure(error, retry)
                }
            } else {
                val alternate = manhwaWwwUrl(target)?.takeIf { error.status == 526 } ?: throw error
                try {
                    fetch(alternate)
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (fallback: Exception) {
                    throw preferredFailure(error, fallback)
                }
            }
        }
    }
    private fun preferredFailure(primary: SourceHttpException, alternate: Exception): Exception {
        val actionable = alternate is SourceVerificationRequired ||
            alternate is SourceHttpException && alternate.status != primary.status
        val reported = if (actionable) alternate else primary
        reported.addSuppressed(if (actionable) primary else alternate)
        return reported
    }

    private fun path(url: String): String? = url.toHttpUrlOrNull()?.takeIf(::approved)?.encodedPath
    private fun image(element: Element?): String {
        if (element == null) return ""
        for (attr in listOf("data-src", "data-bg", "src")) {
            val url = element.absUrl(attr)
            if (url.startsWith("https://")) return url
        }
        val style = Regex("url\\(['\"]?([^)'\"\\s]+)").find(element.attr("style"))?.groupValues?.get(1)
        return style?.let { element.baseUri().toHttpUrl().resolve(it)?.toString() }?.takeIf { it.startsWith("https://") }.orEmpty()
    }
    private fun raw(manga: Manga) = manga.title.endsWith(" raw", true) || sourcePath(manga.id).trimEnd('/').endsWith("-raw")

    suspend fun browse(query: String, page: Int, filter: BrowseFilter): BrowsePage {
        require(page > 0 && filter.facetPath.isBlank()) { "Invalid Manhwa18 browse request." }
        require(filter.language.isBlank() || sourceBrowseLanguages(key).any { it.id == filter.language }) { "Unsupported chapter language." }
        require(filter.category.isBlank() || sourceBrowseCategories(key).any { it.id == filter.category }) { "Unsupported category." }
        require(filter.status in setOf("", "ongoing", "completed", "hiatus")) { "Unsupported publication status." }
        val selectedGenres = if (!com) ccGenres(filter.tags) else if (filter.tags.any { !numericGenre.matches(it) }) {
            val values = filter.tags.map { value ->
                if (numericGenre.matches(value)) value else requireNotNull(genrePath(value)) { "Invalid genre link." }
            }
            val available = tags()
            selectedBrowseTagIds(key, values.toSet(), available).also { selected ->
                require(selected.all(numericGenre::matches)) { "This genre is no longer available. Refresh the source filters." }
            }
        } else filter.tags
        val url = if (com) "$base/tim-kiem".toHttpUrl().newBuilder().apply {
            addQueryParameter("page", "$page")
            if (query.isNotBlank()) addQueryParameter("q", query)
            addQueryParameter("sort", when (filter.sort) { "Views" -> "top"; "Likes" -> "like"; "Title" -> "az"; "Recently added" -> "new"; else -> "update" })
            val genres = selectedGenres + listOfNotNull(filter.category.takeIf { it.isNotEmpty() }, "63".takeIf { filter.language == "ko" })
            require(genres.all(numericGenre::matches)) { "Invalid Manhwa18 genre." }
            if (genres.isNotEmpty()) addQueryParameter("accept_genres", genres.joinToString(","))
            if (filter.status.isNotEmpty()) addQueryParameter("status", when (filter.status) { "ongoing" -> "1"; "hiatus" -> "2"; "completed" -> "3"; else -> throw IllegalArgumentException("Unsupported status") })
        }.build() else {
            val route = if (query.isNotBlank()) "/search" else {
                val genre = selectedGenres.singleOrNull()
                (genre ?: if (filter.language == "ko" || filter.category == "raw") "/raw" else if (filter.status == "completed") "/completed" else "/webtoons") + "/$page"
            }
            "$base$route".toHttpUrl().newBuilder().apply {
                if (query.isNotBlank()) { addQueryParameter("q", query.replace('\'', '’')); addQueryParameter("page", "$page") }
                addQueryParameter("orderby", when (filter.sort) { "Popularity" -> "trending"; "Rating" -> "rating"; "Title" -> "alphabet"; "Recently added" -> "latest"; else -> "" })
            }.build()
        }
        val doc = document(url.toString().removePrefix(base))
        val unfiltered = parseBrowse(doc)
        val titles = unfiltered.filter { (filter.language.isBlank() || raw(it) == (filter.language == "ko")) &&
            (com || filter.category.isBlank() || raw(it) == (filter.category == "raw")) }
        val more = doc.selectFirst(if (com) ".pagination_wrap a.next" else "#blog-pager li.next a") != null
        val pageResult = BrowsePage(titles, more, unfiltered.map { it.id })
        // This source ignores genre/category/status during text search. Refine the fetched page explicitly.
        return refineMetadata(pageResult, filter, query)
    }

    internal suspend fun refineMetadata(page: BrowsePage, filter: BrowseFilter, query: String): BrowsePage {
        val selected = if (com) emptySet() else ccGenres(filter.tags)
        val refine = !com && (query.isNotBlank() || selected.size > 1 || filter.status.isNotBlank()) &&
            (selected.isNotEmpty() || filter.status.isNotEmpty())
        val result = if (refine) refineCatalog(page, ::details) { manga ->
            val tags = manga.metadata().filter { it.type == "tag" }.mapNotNull { genrePath(it.id) }.toSet()
            if (selected.isNotEmpty() && tags.isEmpty() || filter.status.isNotEmpty() && manga.status.isEmpty())
                throw ContentFailure("Filtered title metadata is unavailable.")
            selected.all { it in tags } && (filter.status.isEmpty() || manga.status.equals(filter.status, true))
        } else page
        if (!com && query.isNotBlank() && filter.sort == "Title (this page)") {
            val sorted = result.titles.sortedBy { it.title.lowercase(java.util.Locale.ROOT) }
            return result.copy(titles = sorted, orderingIds = (sorted + result.incompleteMetadata).map { it.id })
        }
        return result
    }

    fun parseBrowse(doc: Document): List<Manga> = doc.select(if (com) ".thumb-item-flow" else ".page-item, .page-item-detail, .home-item, .manga-item").mapNotNull { card ->
        val a = card.selectFirst(if (com) ".series-title a" else "h3 a") ?: return@mapNotNull null
        val route = path(a.absUrl("href"))?.takeIf { Regex("/$titlePath/[^/]+/?").matches(it) } ?: return@mapNotNull null
        Manga(sourceId(key, route), a.text(), "", image(card.selectFirst(if (com) ".lazy-bg, .img-in-ratio" else "img")))
    }.distinctBy { it.id }

    suspend fun tags(): List<SourceTag> {
        val d = document(if (com) "/tim-kiem" else "/")
        return if (com) d.select("[data-genre-id]").mapNotNull { e ->
            e.attr("data-genre-id").takeIf(numericGenre::matches)?.let { id ->
                val route = (e.takeIf { it.hasAttr("href") } ?: e.selectFirst("a[href]"))
                    ?.absUrl("href")?.let(::path)?.let(::genrePath)
                comTag(id, e.text().trim(), route)
            }
        }.groupBy { it.id }.values.mapNotNull { rows ->
            rows.firstOrNull { it.name.isNotBlank() }?.copy(aliases = rows.flatMap { it.aliases }.toSet())
        }.ifEmpty { comGenres.map { comTag(it.id, it.name) } }.also { knownGenres = it } else d.select("a[href*=/webtoon-genre/]").mapNotNull {
            path(it.absUrl("href"))?.let(::genrePath)?.let { p -> SourceTag(p, it.text().trim()) }
        }.filter { it.name.isNotBlank() }.distinctBy { it.id }
    }

    suspend fun details(manga: Manga): Manga = parseDetails(document(sourcePath(manga.id)), manga)
    fun parseDetails(d: Document, manga: Manga): Manga {
        val tags = if (com) d.select(".series-information a[href*=/genre/]") else d.select(".genres-content a")
        val metadata = JSONArray(tags.mapNotNull { a ->
            val route = path(a.absUrl("href"))?.let(::genrePath) ?: return@mapNotNull null
            val name = a.text().trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val id = if (com) knownGenres.singleOrNull { route in it.aliases || it.name.equals(name, true) }?.id ?: route else route
            SourceTag(id, name)
        }.distinctBy { it.id }.map { tag ->
            JSONObject().put("id", tag.id).put("name", tag.name).put("type", tag.type)
        })
        val statusText = if (com) d.select(".info-item:has(.info-name:contains(Status)) .info-value").text()
            else d.select(".post-content_item:has(.summary-heading:contains(Status)) .summary-content, .minfo:contains(Status) i").text()
        val status = when (statusText.lowercase().replace(" ", "")) { "completed" -> "completed"; "ongoing" -> "ongoing"; "onhold" -> "hiatus"; else -> "" }
        return manga.copy(title = d.selectFirst(if (com) ".series-name a, .au-bento h1" else ".post-title h1")?.ownText()?.ifBlank { manga.title } ?: manga.title,
            cover = image(d.selectFirst(if (com) ".series-cover .img-in-ratio" else ".summary_image img")).ifBlank { manga.cover },
            description = d.selectFirst(if (com) ".summary-content" else ".dsct, .ss-manga, .post-content_item .entry-content")?.text().orEmpty(),
            tagsJson = metadata.toString(), status = status)
    }

    suspend fun chapters(id: String): List<Chapter> {
        val root = sourcePath(id).trimEnd('/')
        val d = document(root)
        return d.select(if (com) "div.au-chgrid a.au-chtile, ul.list-chapters > a" else "ul.row-content-chapter li a").mapNotNull { a ->
            val route = path(a.absUrl("href"))?.takeIf { it.startsWith("$root/") && it.removePrefix("$root/").trim('/').isNotEmpty() } ?: return@mapNotNull null
            val title = a.attr("data-name").ifBlank { a.attr("title") }.ifBlank { a.text() }
            val chapterId = sourceId(key, route)
            val number = Regex("(?i)(?:chapter|chap|ch\\.?)\\s*(\\d+(?:\\.\\d+)?)").find(title)?.groupValues?.get(1)
            val attributes = JSONObject().put("title", title).put("chapter", number)
                .put("translatedLanguage", if (root.endsWith("-raw")) "ko" else "en").put("pages", -1)
            Chapter(chapterId, id, JSONObject().put("id", chapterId).put("attributes", attributes)
                .put("relationships", JSONArray().put(JSONObject().put("type", "manga").put("id", id))).toString())
        }.distinctBy { it.id }.ifEmpty { throw ContentFailure("No chapter links returned by ${sourceNames[key]}. Refresh the title or verify the source.") }
    }
    suspend fun pages(id: String): List<String> = parsePages(document(sourcePath(id)))
        .ifEmpty { throw ContentFailure("No reader images returned by ${sourceNames[key]}.") }
    fun parsePages(d: Document): List<String> = d.select(if (com) "#chapter-content img" else ".read-content img")
        .map(::image).filter { it.isNotBlank() }.distinct()

    companion object {
        val comGenres = listOf("4" to "Adult", "9" to "Doujinshi", "17" to "Harem", "24" to "Manga", "26" to "Manhwa", "28" to "Mature", "33" to "NTR", "36" to "Romance", "57" to "Webtoon", "59" to "Action", "60" to "Comedy", "61" to "BL", "62" to "Horror", "63" to "Raw", "65" to "Art", "68" to "Drama", "174" to "Fantasy")
            .map { SourceTag(it.first, it.second) }
    }
}
