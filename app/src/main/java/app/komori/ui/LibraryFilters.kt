package app.komori.ui

import androidx.compose.runtime.saveable.listSaver
import app.komori.data.LibraryCount
import app.komori.data.Manga
import app.komori.data.Shelf
import app.komori.data.sourceKey
import app.komori.data.sourceNames

internal enum class LibraryDownloadFilter {
    ALL,
    DOWNLOADED,
    NOT_DOWNLOADED;

    val label: String
        get() = when (this) {
            ALL -> "All download states"
            DOWNLOADED -> "Downloaded"
            NOT_DOWNLOADED -> "Not downloaded"
        }
}

/** Independent from the reading status: it only checks whether chapters remain unread. */
internal enum class LibraryReadFilter {
    ALL,
    UNREAD,
    READ;

    val label: String
        get() = when (this) {
            ALL -> "All read states"
            UNREAD -> "Unread titles"
            READ -> "Read titles"
        }
}

/** Filters are ANDed across groups and ORed inside each multi-select group. */
internal data class LibraryFilters(
    val download: LibraryDownloadFilter = LibraryDownloadFilter.ALL,
    val statuses: Set<String> = emptySet(),
    val category: String? = null,
    val sources: Set<String> = emptySet(),
    val favoritesOnly: Boolean = false,
    val read: LibraryReadFilter = LibraryReadFilter.ALL,
) {
    val isEmpty: Boolean
        get() = download == LibraryDownloadFilter.ALL && statuses.isEmpty() &&
            category == null && sources.isEmpty() && !favoritesOnly && read == LibraryReadFilter.ALL
}

/** Custom-library chips replace the current selection; tapping the active chip clears it. */
internal fun nextLibrarySelection(current: String?, tapped: String): String? =
    tapped.takeIf { it != current }

/** Resolves the visible source label for a filter key, never guessing another source. */
internal fun librarySourceLabel(key: String): String =
    if (key == "local") "Local"
    else sourceNames[key] ?: key.ifBlank { "Unknown source" }

internal fun librarySourceKeys(titles: List<Manga>): List<String> =
    titles.map { sourceKey(it.id) }.distinct().sortedBy { librarySourceLabel(it).lowercase() }

internal fun downloadedMangaIds(downloads: List<app.komori.data.Download>): Set<String> =
    downloads.filter { it.done > 0 }.map { it.mangaId }.toSet()

internal enum class LibraryCollection(val label: String) {
    SAVED("Saved"), LIKED("Liked"), HISTORY("History"), DOWNLOADED("Downloaded");

    companion object {
        fun fromRoute(route: String) = entries.firstOrNull { route == "collection:${it.label}" } ?: SAVED
    }
}

internal fun collectionTitles(
    collection: LibraryCollection,
    ownedTitles: List<Manga>,
    shelf: List<Shelf>,
    downloadedIds: Set<String>,
    titlesById: Map<String, Manga>,
): List<Manga> {
    // Download ownership does not require a Shelf row, let alone a Saved flag.
    if (collection == LibraryCollection.DOWNLOADED) return ownedTitles.filter { it.id in downloadedIds }
    return shelf.mapNotNull {
        val included = when (collection) {
            LibraryCollection.SAVED -> it.saved
            LibraryCollection.LIKED -> it.liked
            LibraryCollection.HISTORY -> it.lastRelease != null
            LibraryCollection.DOWNLOADED -> false
        }
        if (included) titlesById[it.mangaId] else null
    }
}

internal fun filterLibraryTitles(
    titles: List<Manga>,
    shelfById: Map<String, Shelf>,
    counts: Map<String, LibraryCount>,
    downloadedIds: Set<String>,
    categoriesByTitle: Map<String, Set<String>>,
    filters: LibraryFilters,
): List<Manga> = titles.filter { title ->
    val shelf = shelfById[title.id]
    val categories = categoriesByTitle[title.id].orEmpty()
    val chapters = counts[title.id]
    val downloadMatches = when (filters.download) {
        LibraryDownloadFilter.ALL -> true
        LibraryDownloadFilter.DOWNLOADED -> title.id in downloadedIds
        LibraryDownloadFilter.NOT_DOWNLOADED -> title.id !in downloadedIds
    }
    val readMatches = when (filters.read) {
        LibraryReadFilter.ALL -> true
        LibraryReadFilter.UNREAD -> chapters != null && chapters.unread > 0
        LibraryReadFilter.READ -> chapters != null && chapters.total > 0 && chapters.unread == 0
    }
    downloadMatches &&
        readMatches &&
        (filters.statuses.isEmpty() || shelf?.status in filters.statuses) &&
        (filters.category == null || filters.category in categories) &&
        (filters.sources.isEmpty() || sourceKey(title.id) in filters.sources) &&
        (!filters.favoritesOnly || shelf?.liked == true)
}

private const val FILTER_SEPARATOR = "\u001F"

internal val LibraryFiltersSaver =
    listSaver<LibraryFilters, Any>(
        save = {
            listOf(
                it.download.name,
                it.statuses.joinToString(FILTER_SEPARATOR),
                it.category.orEmpty(),
                it.sources.joinToString(FILTER_SEPARATOR),
                it.favoritesOnly,
                it.read.name,
            )
        },
        restore = {
            LibraryFilters(
                download = runCatching {
                    LibraryDownloadFilter.valueOf(it[0] as String)
                }.getOrDefault(LibraryDownloadFilter.ALL),
                statuses = (it[1] as String).split(FILTER_SEPARATOR).filter(String::isNotEmpty).toSet(),
                category = (it[2] as String).takeIf(String::isNotEmpty),
                sources = (it[3] as String).split(FILTER_SEPARATOR).filter(String::isNotEmpty).toSet(),
                favoritesOnly = it[4] as Boolean,
                read = runCatching {
                    LibraryReadFilter.valueOf(it[5] as String)
                }.getOrDefault(LibraryReadFilter.ALL),
            )
        },
    )
