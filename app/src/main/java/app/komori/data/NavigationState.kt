package app.komori.data

import org.json.JSONArray
import org.json.JSONObject

enum class ReaderDestination { RESUME, FIRST, LAST, PAGE, CHECKPOINT }

/** Saved identifiers, never result lists, page manifests, images or session credentials. */
data class NavigationState(
    val tab: Int = 0,
    val source: String = "",
    val query: String = "",
    val filter: BrowseFilter = BrowseFilter(),
    val title: String = "",
    val reader: String = "",
    val page: Int = 0,
    val creator: Creator? = null,
    val readerDestination: ReaderDestination = ReaderDestination.CHECKPOINT,
    val readerOffline: Boolean? = null,
    val readerFraction: Float? = null,
    val readerCompleteOnly: Boolean = false,
) {
    fun encode(): String = JSONObject()
        .put("tab", tab.coerceIn(0, COMPRESS_TAB)).put("source", source.take(64)).put("query", query.take(MAX_QUERY))
        .put("title", title.take(2048)).put("reader", reader.take(2048)).put("page", page.coerceAtLeast(0))
        .put("sort", filter.sort.take(128)).put("searchType", filter.searchType.take(32))
        .put("facet", filter.facetPath.take(2048)).put("language", filter.language.take(64))
        .put("category", filter.category.take(128)).put("tags", JSONArray(filter.tags.take(MAX_TAGS)))
        .put("status", filter.status.take(32)).put("ratings", JSONArray(filter.ratings.sorted()))
        .apply {
            if (reader.isNotEmpty()) {
                put("readerDestination", readerDestination.name)
                readerOffline?.let { put("readerOffline", it) }
                readerFraction?.takeIf(Float::isFinite)?.let { put("readerFraction", it.coerceIn(0f, 1f).toDouble()) }
                if (readerCompleteOnly) put("readerCompleteOnly", true)
            }
        }
        .apply { creator?.let { put("creator", JSONObject().put("id", it.id.take(2048)).put("name", it.name.take(512)).put("role", it.role.take(32))) } }
        .toString()

    companion object {
        // Persisted tab IDs: append new destinations rather than renumbering existing ones.
        internal const val COMPRESS_TAB = 5
        internal const val MAX_QUERY = 512
        internal const val MAX_TAGS = 20

        fun decode(text: String?): NavigationState? {
            if (text == null || text.length > 32768) return null
            return try {
                val o = JSONObject(text)
                val creator = o.optJSONObject("creator")?.let { Creator(it.getString("id"), it.getString("name"), it.getString("role")) }
                val tags = o.optJSONArray("tags") ?: JSONArray()
                NavigationState(o.optInt("tab").coerceIn(0, COMPRESS_TAB), o.optString("source"), o.optString("query"),
                    BrowseFilter(o.optString("sort"), (0 until minOf(tags.length(), MAX_TAGS)).map { tags.getString(it) }.toSet(),
                        o.optString("searchType", "Title"), o.optString("facet"), o.optString("language"), o.optString("category"), o.optString("status"),
                        o.optJSONArray("ratings")?.let { r -> (0 until minOf(r.length(), 4)).map { r.getString(it) }.toSet() } ?: setOf("safe", "suggestive")),
                    o.optString("title"), o.optString("reader"), o.optInt("page").coerceAtLeast(0), creator,
                    ReaderDestination.entries.firstOrNull { it.name == o.optString("readerDestination") }
                        ?: ReaderDestination.CHECKPOINT,
                    o.opt("readerOffline") as? Boolean,
                    o.optDouble("readerFraction").takeIf(Double::isFinite)?.coerceIn(0.0, 1.0)?.toFloat(),
                    o.optBoolean("readerCompleteOnly"))
            } catch (_: org.json.JSONException) { null }
        }
    }
}
