package app.komori.data

import org.json.JSONArray
import org.json.JSONObject

private const val ID_LIMIT = 512

// A source can advance its revision when its actual request order changes.
// Existing string-only snapshots are always revision zero.
internal const val LEGACY_AUTHOR_BASELINE_REVISION = 0

internal data class AuthorRequestOrder(val process: String, val sequence: Long) {
    fun isAfter(other: AuthorRequestOrder) = process == other.process && sequence > other.sequence
}

internal data class AuthorBaseline(
    val revision: Int,
    val known: Set<String>,
    val unresolvedAtBaseline: Set<String> = emptySet(),
    val orderedBy: AuthorRequestOrder? = null,
) {
    fun encode(): String = JSONArray().apply {
        // Keep the original, string-only encoding when no extension is needed.
        if (revision != 0 || unresolvedAtBaseline.isNotEmpty() || orderedBy != null) {
            put(JSONObject().put("authorBaselineRevision", revision)
                .put("unresolvedAtBaseline", JSONArray(unresolvedAtBaseline.toList())).apply {
                    orderedBy?.let {
                        put("requestProcess", it.process)
                        put("requestSequence", it.sequence)
                    }
                })
        }
        known.forEach { put(it) }
    }.toString()

    companion object {
        fun decode(value: String): AuthorBaseline {
            val rows = JSONArray(value)
            val metadata = rows.optJSONObject(0)?.takeIf { it.has("authorBaselineRevision") }
            val unresolved = metadata?.optJSONArray("unresolvedAtBaseline")
            fun values(array: JSONArray, start: Int) =
                (start until array.length()).asSequence().map { array.getString(it) }.take(ID_LIMIT)
                    .toCollection(linkedSetOf())
            return AuthorBaseline(
                metadata?.getInt("authorBaselineRevision") ?: 0,
                values(rows, if (metadata == null) 0 else 1),
                unresolved?.let { values(it, 0) }.orEmpty(),
                metadata?.let { fields ->
                    fields.optString("requestProcess").takeIf { it.isNotEmpty() }?.let {
                        AuthorRequestOrder(it, fields.getLong("requestSequence"))
                    }
                },
            )
        }
    }
}

internal data class AuthorBaselineChange(val baseline: AuthorBaseline, val added: List<Manga>, val partial: Boolean)

internal fun advanceAuthorBaseline(
    old: AuthorBaseline?, revision: Int, page: BrowsePage, late: Boolean = false, silent: Boolean = false,
    additionallyKnown: Set<String> = emptySet(),
): AuthorBaselineChange {
    val fresh = page.titles.distinctBy { it.id }
    val freshIds = fresh.mapTo(linkedSetOf()) { it.id }
    val unresolved = (page.incompleteCreatorTitles + page.incompleteMetadata)
        .mapTo(linkedSetOf()) { it.id } - freshIds
    val establishing = old == null || old.revision != revision
    val protected = old?.unresolvedAtBaseline.orEmpty() + if (establishing || silent) unresolved else emptySet()
    val pending = protected - freshIds
    if (pending.size > ID_LIMIT) throw ContentFailure("Too many works need verification before establishing the author baseline.")
    val ordered = if (late) old?.known.orEmpty() + freshIds else freshIds + old?.known.orEmpty()
    val known = ordered.take(ID_LIMIT).toCollection(linkedSetOf())
    val previous = if (establishing || silent) null else old?.let { it.known + it.unresolvedAtBaseline + additionallyKnown }
    return AuthorBaselineChange(
        AuthorBaseline(revision, known, pending, old?.orderedBy),
        LibraryUpdateDiff.works(previous, fresh),
        unresolved.isNotEmpty(),
    )
}
