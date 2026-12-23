package app.komori.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

internal class IndonesianComicSource(
    private val client: OkHttpClient,
    private val key: String,
    private val origin: HttpUrl = sourceOrigins.getValue(key).toHttpUrl(),
) {
    private val poi = key == "mangapoi"
    private val name = sourceNames.getValue(key)
    private val titleRoute = Regex("/${if (poi) "series" else "komik"}/[a-z0-9-]+/?")
    private val chapterRoute = Regex("/[a-z0-9][a-z0-9._-]*-chapter-[a-z0-9._-]+/?")
    private val genreRoute = Regex(if (poi) "/genre/[a-z0-9-]+/?" else "/genres/[a-z0-9-]+/?")
    private val chapterNumber = Regex("""\b(?:chapter|chap\.?|ch\.?)\s*(\d+(?:\.\d+)?)\b""", RegexOption.IGNORE_CASE)
    private val bareNumber = Regex("""^\d+(?:\.\d+)?$""")

    private fun sameOrigin(url: HttpUrl): Boolean =
        url.scheme == origin.scheme && url.port == origin.port && url.username.isEmpty() && url.password.isEmpty() &&
            (url.host == origin.host || origin.host in sourceSessionHosts(key) && url.host in sourceSessionHosts(key))

    private fun route(url: String, pattern: Regex): String? = url.toHttpUrlOrNull()
        ?.takeIf { sameOrigin(it) && pattern.matches(it.encodedPath) }?.encodedPath?.trimEnd('/')?.plus("/")

    private fun genrePath(value: String): String? {
        val path = value.toHttpUrlOrNull()?.takeIf(::sameOrigin)?.encodedPath
            ?: value.takeIf { it.startsWith('/') && !it.startsWith("//") && '?' !in it && '#' !in it }
            ?: return null
        return path.takeIf(genreRoute::matches)?.trimEnd('/')?.plus("/")
    }

    private fun image(url: String): String? = url.toHttpUrlOrNull()
        ?.takeIf(::isSecureSourceOrigin)
        ?.toString()

    private suspend fun document(url: HttpUrl, expectedPath: String? = null): Document = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("Referer", origin.toString())
            .tag(SourceRequestContext::class.java, SourceRequestContext(key)).build()
        client.newCall(request).readResponse { response ->
            if (!response.isSuccessful) throw httpFailure(response, key)
            val location = response.request.url
            if (!sameOrigin(location) || expectedPath != null && location.encodedPath.trimEnd('/') != expectedPath.trimEnd('/'))
                throw ContentFailure("$name returned a different page.")
            val stream = response.body?.source() ?: throw ContentFailure("$name returned an empty response.")
            if (stream.request(8L * 1024 * 1024 + 1)) throw ContentFailure("The $name page is too large.")
            Jsoup.parse(stream.readUtf8(), location.toString()).also { html ->
                if (html.title().contains("Just a moment", true) || html.selectFirst("#cf-error-details") != null)
                    throw SourceVerificationRequired(key)
                val canonical = html.selectFirst("link[rel=canonical][href]")?.absUrl("href")?.toHttpUrlOrNull()
                if (expectedPath != null && canonical != null &&
                    (!sameOrigin(canonical) || canonical.encodedPath.trimEnd('/') != expectedPath.trimEnd('/')))
                    throw ContentFailure("$name declared a different page.")
            }
        }
    }

    suspend fun browse(query: String, page: Int, filter: BrowseFilter): BrowsePage {
        val tags = filter.tags
        require(page in 1 until Int.MAX_VALUE && tags.size <= 1 && filter.copy(tags = emptySet()) == BrowseFilter()) {
            "$name supports title search, genre browsing and its default sort."
        }
        val genre = tags.singleOrNull()?.let { requireNotNull(genrePath(it)) { "Invalid $name genre." } }
        require(genre == null || query.isBlank()) { "$name supports title search or genre browsing separately." }
        val url = if (genre != null) {
            origin.newBuilder().encodedPath(if (page == 1) genre else "${genre}page/$page/").build()
        } else {
            origin.newBuilder().encodedPath(if (page == 1) "/" else "/page/$page/")
                .apply { if (query.isNotBlank()) addQueryParameter("s", query) }.build()
        }
        val expectedNext = if (genre != null) {
            origin.newBuilder().encodedPath("${genre}page/${page + 1}/").build()
        } else {
            origin.newBuilder().encodedPath("/page/${page + 1}/")
                .apply { if (query.isNotBlank()) addQueryParameter("s", query) }.build()
        }
        val doc = document(url)
        val titles = doc.select(if (poi) ".flexbox3-item, .flexbox2-item" else "article.md-card").mapNotNull { card ->
            val title = card.selectFirst(if (poi) ".flexbox3-side .title a[href], .flexbox2-content > a[title][href]"
                else "a.md-card-title[href]") ?: return@mapNotNull null
            val path = route(title.absUrl("href"), titleRoute) ?: return@mapNotNull null
            val label = title.attr("title").ifBlank { title.text() }.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val cover = card.selectFirst(if (poi) ".flexbox3-content > a[href], .flexbox2-content > a[href]" else "a.md-card-cover[href]")
                ?.takeIf { route(it.absUrl("href"), titleRoute) == path }
                ?.selectFirst("img")
            Manga(sourceId(key, path), label, card.selectFirst(if (poi) ".synops" else ".md-card-excerpt")?.text().orEmpty(),
                cover?.let { image(it.absUrl("data-lazy-src")) ?: image(it.absUrl("data-src")) ?: image(it.absUrl("src")) }.orEmpty())
        }.distinctBy { it.id }
        val next = doc.select(".md-pager a[href], .pagination a[href], a.next.page-numbers[href]").any {
            val nextUrl = it.absUrl("href").toHttpUrlOrNull() ?: return@any false
            sameOrigin(nextUrl) && nextUrl.encodedPath.trimEnd('/') == expectedNext.encodedPath.trimEnd('/') &&
                nextUrl.queryParameter("s").orEmpty() == expectedNext.queryParameter("s").orEmpty()
        }
        if (titles.isEmpty() && !(query.isNotBlank() && (doc.selectFirst(".listupd h3")?.text() == "Tidak Ditemukan" ||
                poi && doc.selectFirst(".flexbox2") != null && doc.selectFirst(".flexbox2-item") == null)))
            throw ContentFailure("No $name titles could be read from the catalog.")
        return BrowsePage(titles, next)
    }

    private suspend fun load(id: String, pattern: Regex): Document {
        val path = sourcePath(id)
        if (sourceKey(id) != key || !pattern.matches(path)) throw ContentFailure("Invalid $name page address.")
        return document(origin.newBuilder().encodedPath(path).build(), path)
    }

    suspend fun details(manga: Manga): Manga {
        val doc = load(manga.id, titleRoute)
        val title = doc.selectFirst(if (poi) ".series-title h2" else "h1.md-sh-title")?.text()?.takeIf { it.isNotBlank() }
            ?: throw ContentFailure("No $name title details were found.")
        val genres = doc.select(if (poi) ".series-genres a[href]" else ".md-sh-genres a[href], #mdPaneInfo .md-chips a[href]")
            .mapNotNull { link ->
                val path = route(link.absUrl("href"), genreRoute) ?: return@mapNotNull null
                val label = link.text().trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                SourceTag(path, label)
            }.distinctBy { it.id }
        val statusElement = doc.selectFirst(if (poi) ".series-infoz .status" else ".md-sh-tags .md-pill-st")
        val status = normalizeStatus(statusElement?.let { "${it.text()} ${it.className()}" })
        return manga.copy(title = title,
            description = doc.selectFirst(if (poi) ".series-synops" else ".md-syn")?.text()?.ifBlank { manga.description } ?: manga.description,
            cover = doc.selectFirst(if (poi) ".series-thumb img" else ".md-sh-cover img")
                ?.let { image(it.absUrl("data-lazy-src")) ?: image(it.absUrl("data-src")) ?: image(it.absUrl("src")) } ?: manga.cover,
            status = status ?: manga.status,
            tagsJson = JSONArray(genres.map { tag ->
                JSONObject().put("id", tag.id).put("name", tag.name).put("type", tag.type)
            }).toString())
    }

    private fun normalizeStatus(raw: String?): String? {
        val text = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            "complete" in text || "tamat" in text || "selesai" in text -> "completed"
            "ongoing" in text || "berjalan" in text -> "ongoing"
            "hiatus" in text || "on hold" in text -> "hiatus"
            "cancel" in text -> "cancelled"
            else -> null
        }
    }

    suspend fun chapters(id: String): List<Chapter> {
        val doc = load(id, titleRoute)
        val links = doc.select(if (poi) ".series-chapterlist .flexch-infoz a[href]" else "#chapterlist li > a[href]")
        val expected = doc.selectFirst("#mdTabChapter small")?.text()?.replace(",", "")?.toIntOrNull()
        if (expected != null && links.size < expected) throw ContentFailure("The $name chapter list is incomplete.")
        return links.mapNotNull { link ->
            val path = route(link.absUrl("href"), chapterRoute) ?: return@mapNotNull null
            val visibleLabel = link.selectFirst(if (poi) "span:not(.date)" else ".chapternum")?.text()?.trim().orEmpty()
            val fallbackLabel = link.clone().apply { select(".date, time").remove() }.text().trim()
            val dataNumber = link.parent()?.attr("data-num")?.trim().orEmpty()
            val pathLabel = path.substringAfterLast("-chapter-").trim('-', '/')
            val label = visibleLabel.takeIf { it.isNotEmpty() }
                ?: fallbackLabel.takeIf { it.isNotEmpty() }
                ?: dataNumber.takeIf { it.isNotEmpty() }
                ?: pathLabel.takeIf { it.isNotEmpty() }
                ?: "Unnumbered chapter"
            val number = chapterNumber.find(label)?.groupValues?.get(1)
                ?: bareNumber.matchEntire(label)?.value
                ?: dataNumber.takeIf(bareNumber::matches)
            val chapter = sourceId(key, path)
            val date = link.selectFirst("time[datetime]")?.attr("datetime").orEmpty()
            val attributes = JSONObject().put("chapter", number ?: JSONObject.NULL)
                .put("title", label).put("translatedLanguage", "id").put("pages", -1).put("publishAt", date)
            Chapter(chapter, id, JSONObject().put("id", chapter).put("attributes", attributes)
                .put("relationships", JSONArray().put(JSONObject().put("type", "manga").put("id", id))).toString())
        }.distinctBy { it.id }.ifEmpty { throw ContentFailure("No $name chapters could be read.") }
    }

    suspend fun pages(id: String): List<String> {
        val doc = load(id, chapterRoute)
        if (poi) {
            val pages = doc.select(".reader-area .lazy-img-wrapper > img")
            if (pages.size !in 1..MAX_CHAPTER_PAGES) throw ContentFailure("No $name page list was found.")
            return pages.map { page ->
                image(page.absUrl("data-src")) ?: image(page.absUrl("src"))
                ?: throw ContentFailure("The $name reader contains an invalid page address.")
            }
        }
        val script = doc.selectFirst("script#md-reader-json")
            ?: throw ContentFailure("No ManhwaDesu reader manifest was found.")
        val reader = JSONObject(script.data())
        if (reader.optBoolean("protected") || reader.optBoolean("is_novel"))
            throw ContentFailure("This ManhwaDesu chapter is not available as public image pages.")
        val defaultSource = reader.optString("defaultSource")
        val images = reader.optJSONArray("sources")?.objects().orEmpty()
            .sortedBy { if (it.optString("source") == defaultSource) 0 else 1 }
            .firstNotNullOfOrNull { it.optJSONArray("images")?.takeIf { images -> images.length() in 1..MAX_CHAPTER_PAGES } }
            ?: throw ContentFailure("No complete ManhwaDesu page list was found.")
        return (0 until images.length()).map { i ->
            image(images.optString(i)) ?: throw ContentFailure("The ManhwaDesu reader contains an invalid page address.")
        }
    }
}
