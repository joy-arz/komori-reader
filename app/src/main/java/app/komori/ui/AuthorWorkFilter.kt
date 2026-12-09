package app.komori.ui

import app.komori.data.*
import org.json.JSONObject

/** Catalog metadata and Library state are distinct; filtering never highlights saved titles. */
data class AuthorWorkFilter(
    val sources: Set<String> = emptySet(),
    val query: String = "",
    val language: String = "",
    val category: String = "",
    val tags: String = "",
    val library: String = "All works",
    val status: String = "",
) {
    val needsMetadata get() = language.isNotBlank() || category.isNotBlank() || tags.isNotBlank()
    val active get() = this != AuthorWorkFilter()
    val nativeLanguage get() = when (coverLanguage(language)?.code) { "jp" -> "ja"; "sp" -> "es"; "kr" -> "ko"; "ch" -> "zh"; else -> language }

    fun includesSource(id: String): Boolean = sources.isEmpty() || sourceKey(id) in sources

    /** Managing a followed creator can open them even when the feed excludes their source. */
    fun forCreator(id: String): AuthorWorkFilter = if (includesSource(id)) this else copy(sources = emptySet())

    fun matches(title: Manga, owners: Collection<Creator>): Boolean {
        if (!includesSource(title.id)) return false
        if (searchTerm.isNotEmpty() && !title.title.contains(searchTerm, true) && owners.none { it.name.contains(searchTerm, true) }) return false
        if (language.isNotBlank()) {
            if (sourceKey(title.id) != "mangadex" && title.coverLanguages().none { it.code == languageCode }) return false
        }
        if (categoryTerm.isEmpty() && requestedTags.isEmpty()) return true
        val metadata = title.metadata()
        if (categoryTerm.isNotEmpty() && metadata.none { it.type == "category" && it.name.contains(categoryTerm, true) }) return false
        return requestedTags.all { tag -> metadata.any { it.name.contains(tag, true) } }
    }

    private val searchTerm = query.trim()
    private val categoryTerm = category.trim()
    private val requestedTags = tags.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    private val languageCode = coverLanguage(language)?.code ?: language

    fun matchesLibrary(shelf: Shelf?): Boolean = when (library) {
        "Saved" -> shelf?.saved == true
        "Not saved" -> shelf?.saved != true
        "Liked" -> shelf?.liked == true
        else -> true
    } && (status.isBlank() || shelf?.status == status)

    fun encode(): String = JSONObject().put("sources", sources.joinToString(",")).put("query", query).put("language", language)
        .put("category", category).put("tags", tags).put("library", library).put("status", status).toString()

    companion object {
        fun decode(value: String): AuthorWorkFilter = runCatching {
            val o = JSONObject(value)
            AuthorWorkFilter(o.optString("sources").split(',').filter { it in sourceNames }.toSet(), o.optString("query").take(256),
                o.optString("language").take(16), o.optString("category").take(128), o.optString("tags").take(512),
                o.optString("library", "All works"), o.optString("status"))
        }.getOrDefault(AuthorWorkFilter())
    }
}

/** Local enrichment owns metadata failures; only verified native filters are sent to the source. */
internal fun authorBrowseFilter(source: String, sort: AuthorSort, filter: AuthorWorkFilter) = BrowseFilter(
    sort = sort.sourceSort(source), language = if (source in setOf("mangadex", "nhentai")) filter.nativeLanguage else "",
)
