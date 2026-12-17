package app.komori.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.json.JSONArray

interface MangaSource {
    suspend fun search(query: String, offset: Int = 0, creator: Creator? = null): List<Manga>

    suspend fun chapters(mangaId: String, language: String): List<Chapter>

    suspend fun languages(mangaId: String): List<String>

    suspend fun pages(chapterId: String, saver: Boolean): List<String>
}

class MangaDex(val client: OkHttpClient, private val baseUrl: String = "https://api.mangadex.org") :
    MangaSource {
    private val compatibilityClient by lazy {
        client
            .newBuilder()
            .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
            .connectionPool(okhttp3.ConnectionPool())
            .build()
    }
    private var compatibilityUntil = 0L
    private val throttle = Mutex()
    private var lastRequest = 0L

    private suspend fun json(
        path: String,
        params: List<Pair<String, String>> = emptyList(),
    ): JSONObject =
        withContext(Dispatchers.IO) {
            throttle.withLock {
                val wait = 300 - ((System.nanoTime() / 1_000_000) - lastRequest)
                if (wait > 0) delay(wait)
                lastRequest = (System.nanoTime() / 1_000_000)
                val url =
                    "$baseUrl/$path"
                        .toHttpUrl()
                        .newBuilder()
                        .apply { params.forEach { addQueryParameter(it.first, it.second) } }
                        .build()
                val request =
                    Request.Builder()
                        .url(url)
                        .header(
                            "User-Agent",
                            "Komori/${app.komori.BuildConfig.VERSION_NAME} (Android reader)",
                        )
                        .build()
                SourceCooldowns.check(request, "mangadex")
                suspend fun fetch(connection: OkHttpClient): JSONObject =
                    connection.newCall(request).readResponse { response ->
                        if (!response.isSuccessful) throw httpFailure(response, "mangadex")
                        val body = response.body?.source() ?: throw IOException("Empty response")
                        if (body.request(8L * 1024 * 1024 + 1)) throw ContentFailure("MangaDex response exceeds 8 MB. Try a narrower request.")
                        JSONObject(body.readUtf8())
                    }
                val usingCompatibility = System.nanoTime() < compatibilityUntil
                try {
                    fetch(if (usingCompatibility) compatibilityClient else client)
                } catch (e: IOException) {
                    if (!isConnectionReset(e)) throw e
                    // One safe GET retry on a separate HTTP/1.1 pool, without weakening TLS.
                    // HTTP errors, verification and rate limits never enter this path.
                    delay(1000)
                    fetch(if (usingCompatibility) client else compatibilityClient).also {
                        compatibilityUntil =
                            if (usingCompatibility) 0L
                            else System.nanoTime() + TimeUnit.MINUTES.toNanos(15)
                    }
                }
            }
        }

    override suspend fun search(query: String, offset: Int, creator: Creator?): List<Manga> =
        browse(query, offset, creator, BrowseFilter())

    suspend fun tags(): List<SourceTag> =
        json("manga/tag")
            .getJSONArray("data")
            .objects()
            .map {
                SourceTag(
                    it.getString("id"),
                    it.getJSONObject("attributes").getJSONObject("name").getString("en"),
                )
            }
            .sortedBy { it.name }

    suspend fun browse(
        query: String,
        offset: Int,
        creator: Creator?,
        filter: BrowseFilter,
    ): List<Manga> = browsePage(query, offset, creator, filter).titles

    internal suspend fun browsePage(
        query: String,
        offset: Int,
        creator: Creator?,
        filter: BrowseFilter,
    ): BrowsePage {
        val params =
            mutableListOf(
                "limit" to "30",
                "offset" to offset.toString(),
                "includes[]" to "cover_art",
                "includes[]" to "author",
                "includes[]" to "artist",
                "order[${when(filter.sort) { "Rating" -> "rating"
 "Latest updates" -> "latestUploadedChapter"
 "Title" -> "title"
 else -> "followedCount" }}]" to
                    if (filter.sort == "Title") "asc" else "desc",
            )
        filter.tags.forEach { params += "includedTags[]" to it }
        require(filter.ratings.isNotEmpty() && filter.ratings.all { it in setOf("safe", "suggestive", "erotica", "pornographic") }) { "Choose at least one valid content rating." }
        filter.ratings.sorted().forEach { params += "contentRating[]" to it }
        if (filter.language.isNotEmpty()) params += "availableTranslatedLanguage[]" to filter.language
        if (filter.category.isNotEmpty()) params += "originalLanguage[]" to filter.category
        if (filter.status.isNotEmpty()) params += "status[]" to filter.status
        if (query.isNotBlank()) params += "title" to query
        creator?.let { params += (if (it.role == "artist") "artists[]" else "authors[]") to it.id }
        val envelope = json("manga", params)
        val titles = envelope.getJSONArray("data").objects().map(::parseManga)
        val total = envelope.optLong("total", -1)
        val responseOffset = envelope.optLong("offset", offset.toLong())
        val limit = envelope.optLong("limit", 30)
        val hasMore = if (total >= 0 && responseOffset == offset.toLong() && limit in 1..30)
            responseOffset + limit < total else titles.size == 30
        return BrowsePage(titles, hasMore)
    }

    suspend fun details(manga: Manga): Manga =
        parseManga(json("manga/${manga.id}", listOf(
            "includes[]" to "cover_art", "includes[]" to "author", "includes[]" to "artist",
        )).getJSONObject("data")).also {
            require(it.id == manga.id) { "Details belong to another title." }
        }

    private fun parseManga(o: JSONObject): Manga {
        val a = o.getJSONObject("attributes")
        val relationships = o.getJSONArray("relationships").objects()
        val cover =
            relationships
                .firstOrNull { it.optString("type") == "cover_art" }
                ?.optJSONObject("attributes")
                ?.optString("fileName")
        val names = a.getJSONObject("title")
        val title =
            names.nullable("en")
                ?: names.keys().asSequence().firstOrNull()?.let { names.getString(it) }
                ?: "Untitled"
        val creators =
            org.json.JSONArray().apply {
                relationships
                    .filter { it.optString("type") in listOf("author", "artist") }
                    .forEach {
                        put(
                            JSONObject()
                                .put("id", it.getString("id"))
                                .put(
                                    "name",
                                    it.optJSONObject("attributes")?.optString("name")
                                        ?: "Unknown creator",
                                )
                                .put("role", it.getString("type"))
                        )
                    }
            }
        return Manga(
            o.getString("id"),
            title,
            a.optJSONObject("description")?.nullable("en")
                ?: "No English description available.",
            cover?.let {
                "https://uploads.mangadex.org/covers/${o.getString("id")}/$it.256.jpg"
            } ?: "",
            creators.toString(),
            a.optString("status"),
            JSONArray().apply {
                a.optJSONArray("tags")?.objects()?.forEach { tag ->
                    val names = tag.optJSONObject("attributes")?.optJSONObject("name")
                    val name = names?.nullable("en") ?: names?.keys()?.asSequence()?.firstOrNull()?.let { names.getString(it) }
                    if (!name.isNullOrBlank()) put(JSONObject().put("id", tag.getString("id")).put("name", name).put("type", "tag"))
                }
                sourceBrowseCategories("mangadex").find { it.id == a.optString("originalLanguage") }?.let {
                    put(JSONObject().put("id", it.id).put("name", it.name).put("type", it.type))
                }
            }.toString(),
        )
    }

    override suspend fun chapters(mangaId: String, language: String): List<Chapter> {
        val all = mutableListOf<Chapter>()
        val ids = hashSetOf<String>()
        val pagingLimit = 10_000
        var expectedTotal: Int? = null
        fun incomplete(): Nothing = throw IOException("Incomplete chapter list from MangaDex. Please refresh.")
        while (true) {
            val offset = all.size
            val pageSize = minOf(500, pagingLimit - offset)
            val result =
                json(
                    "manga/$mangaId/feed",
                    listOf(
                        "limit" to "$pageSize",
                        "offset" to "$offset",
                        "includes[]" to "scanlation_group",
                        "order[chapter]" to "asc",
                        "includeFuturePublishAt" to "0",
                        // Omit includeExternalUrl: 1 means external-only, 0 hosted-only.
                        "includeUnavailable" to "1",
                    ) +
                        if (language == "*") emptyList()
                        else listOf("translatedLanguage[]" to language),
                )
            val total = result.opt("total") as? Int ?: incomplete()
            if (result.opt("offset") != offset || total < offset ||
                (expectedTotal != null && total != expectedTotal)
            ) incomplete()
            if (total > pagingLimit)
                throw IOException("This title exceeds the source's chapter paging limit.")
            expectedTotal = total
            val batch = result.optJSONArray("data") ?: incomplete()
            val count = batch.length()
            if (count > pageSize || count > total - offset || (count == 0 && offset < total)) incomplete()
            // Each row must contribute a new release before the offset can advance.
            for (i in 0 until count) {
                val row = batch.optJSONObject(i) ?: incomplete()
                val id = row.opt("id") as? String ?: incomplete()
                if (id.isBlank() || !ids.add(id)) incomplete()
                all += Chapter(id, mangaId, row.toString())
            }
            if (all.size == total) return all
        }
    }

    override suspend fun languages(mangaId: String): List<String> {
        val values =
            json("manga/$mangaId")
                .getJSONObject("data")
                .getJSONObject("attributes")
                .optJSONArray("availableTranslatedLanguages") ?: return emptyList()
        return (0 until values.length())
            .mapNotNull {
                values.optString(it).takeIf { code -> code.isNotBlank() && code != "null" }
            }
            .sorted()
    }

    override suspend fun pages(chapterId: String, saver: Boolean): List<String> {
        val result = json("at-home/server/$chapterId", listOf("forcePort443" to "true"))
        val chapter = result.getJSONObject("chapter")
        val preferred = if (saver) "dataSaver" else "data"
        val field = if ((chapter.optJSONArray(preferred)?.length() ?: 0) == 0) {
            if (saver) "data" else "dataSaver"
        } else preferred
        val files = chapter.getJSONArray(field)
        val path = if (field == "dataSaver") "data-saver" else "data"
        return (0 until files.length()).map {
            "${result.getString("baseUrl")}/$path/${chapter.getString("hash")}/${files.getString(it)}"
        }
    }

    companion object {
        fun client(dns: okhttp3.Dns = SourceDns.Default) =
            OkHttpClient.Builder()
                .dns(dns)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(40, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.SECONDS)
                .build()
    }
}
