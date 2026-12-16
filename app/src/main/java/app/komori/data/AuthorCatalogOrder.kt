package app.komori.data

/** Request semantics shared by the Authors screen and background checks. */
internal enum class AuthorCatalogOrder {
    NEWEST, POPULAR;

    fun sourceSort(source: String): String = when (this) {
        NEWEST -> when (source) {
            "mangadex", "asura" -> "Latest updates"
            in atsumaruSources -> "Recently added"
            else -> "Latest"
        }
        POPULAR -> when (source) {
            "mangadex", "asura", in atsumaruSources -> "Popularity"
            "nhentai" -> "Popular all time"
            else -> "Popular"
        }
    }
}

internal fun scheduledAuthorBaselineRevision(source: String): Int =
    if (source in atsumaruSources) 1 else LEGACY_AUTHOR_BASELINE_REVISION
