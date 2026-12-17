package app.komori.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class SavedSearch(val id: String, val name: String, val navigation: NavigationState)

fun savedSearches(text: String): List<SavedSearch> = try {
    JSONArray(text).objects().take(100).mapNotNull { o ->
        val state = NavigationState.decode(o.optString("navigation")) ?: return@mapNotNull null
        if (state.source !in sourceNames) null else SavedSearch(o.getString("id"), o.getString("name"), state)
    }
} catch (_: org.json.JSONException) { emptyList() }

internal fun savedSearchJson(rows: List<SavedSearch>): String {
    return boundedSearches(rows.map(::encodeSearch))
}

private fun encodeSearch(row: SavedSearch): JSONObject {
    require(row.name.isNotBlank() && row.name.length <= 100) { "Search names must contain 1–100 characters." }
    require(Charsets.UTF_8.newEncoder().canEncode(row.toString())) { "The search contains incomplete Unicode text. Edit it before saving." }
    val state = row.navigation
    require(state.source in sourceNames) { "Choose a source first." }
    require(state.query.length <= NavigationState.MAX_QUERY) { "Shorten the search to ${NavigationState.MAX_QUERY} characters or fewer before saving." }
    require(state.filter.tags.size <= NavigationState.MAX_TAGS) { "Select ${NavigationState.MAX_TAGS} tags or fewer before saving." }
    val encoded = state.encode()
    require(NavigationState.decode(encoded) == state) { "This search is too large or has filters that cannot be saved as entered." }
    return JSONObject().put("id", row.id).put("name", row.name).put("navigation", encoded)
}

private fun boundedSearches(rows: List<Any>): String {
    require(rows.size <= 100) { "The saved-search limit is 100." }
    return JSONArray(rows).toString().also {
        require(it.length <= 128 * 1024) { "Saved searches exceed the size limit." }
        require(Charsets.UTF_8.newEncoder().canEncode(it)) {
            "Existing saved searches contain incomplete Unicode text. No changes were saved."
        }
    }
}

/** Mutations preserve raw rows, including legacy entries the UI cannot open. */
internal fun editSavedSearches(text: String, id: String, replacement: SavedSearch? = null): String {
    val source = try {
        JSONArray(text)
    } catch (error: JSONException) {
        throw ContentFailure("Existing saved searches could not be read. No changes were saved.", error)
    }
    val retained = (0 until source.length()).map(source::get)
        .filterNot { it is JSONObject && it.optString("id") == id }
    if (replacement == null && retained.size == source.length()) return text
    val rows = if (replacement == null) retained else retained + encodeSearch(replacement)
    return boundedSearches(rows)
}
