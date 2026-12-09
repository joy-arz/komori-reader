package app.komori.ui

import app.komori.data.Download
import app.komori.data.LibraryCount
import app.komori.data.Manga
import app.komori.data.Shelf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryFiltersTest {
    private val first = Manga("asura:first", "First", "", "")
    private val second = Manga("hive:second", "Second", "", "")
    private val third = Manga("mangadex:third", "Third", "", "")
    private val titles = listOf(first, second, third)
    private val shelf = listOf(
        Shelf(first.id, saved = true, liked = true, status = "Reading"),
        Shelf(second.id, saved = true, liked = false, status = "Completed"),
        Shelf(third.id, saved = true, liked = true, status = "Reading"),
    ).associateBy { it.mangaId }
    private val counts = listOf(
        LibraryCount(first.id, 10, 4),
        LibraryCount(second.id, 8, 0),
        LibraryCount(third.id, 12, 2),
    ).associateBy { it.mangaId }
    private val categories = mapOf(
        first.id to setOf("action", "favorites"),
        second.id to setOf("romance"),
        third.id to emptySet(),
    )

    private fun ids(
        filters: LibraryFilters,
        downloaded: Set<String> = setOf(first.id),
    ): List<String> = filterLibraryTitles(titles, shelf, counts, downloaded, categories, filters).map { it.id }

    @Test
    fun emptyFiltersKeepEveryTitle() {
        assertEquals(listOf(first.id, second.id, third.id), ids(LibraryFilters()))
    }

    @Test
    fun downloadFilterUsesCompletedDownloadRecords() {
        val downloads = listOf(
            Download("chapter-a", first.id, "Chapter 1", 4, 4, "Complete"),
            Download("chapter-b", second.id, "Chapter 1", 4, 0, "Complete"),
            Download("chapter-c", third.id, "Chapter 1", 4, 2, "Needs repair"),
        )
        assertEquals(setOf(first.id, third.id), downloadedMangaIds(downloads))
        assertEquals(listOf(second.id), ids(LibraryFilters(download = LibraryDownloadFilter.NOT_DOWNLOADED), setOf(first.id, third.id)))
        assertEquals(listOf(first.id, third.id), ids(LibraryFilters(download = LibraryDownloadFilter.DOWNLOADED), setOf(first.id, third.id)))
    }

    @Test
    fun groupsAreAndedWhileStatusesAndSourcesAreOred() {
        val filters = LibraryFilters(
            statuses = setOf("Reading", "Completed"),
            sources = setOf("asura", "hive"),
            favoritesOnly = true,
        )
        assertEquals(listOf(first.id), ids(filters))
        assertEquals(
            listOf(first.id, third.id),
            ids(filters.copy(sources = setOf("asura", "mangadex"))),
        )
    }

    @Test
    fun oneCustomLibraryIsSelectedAtATime() {
        assertEquals(listOf(first.id), ids(LibraryFilters(category = "action")))
        assertEquals(listOf(second.id), ids(LibraryFilters(category = "romance")))
        assertEquals(listOf(first.id, second.id, third.id), ids(LibraryFilters(category = null)))

        assertEquals("action", nextLibrarySelection(null, "action"))
        assertEquals("romance", nextLibrarySelection("action", "romance"))
        assertNull(nextLibrarySelection("action", "action"))
    }

    @Test
    fun unreadAndReadFiltersAreIndependentFromReadingStatus() {
        assertEquals(listOf(first.id, third.id), ids(LibraryFilters(read = LibraryReadFilter.UNREAD)))
        assertEquals(listOf(second.id), ids(LibraryFilters(read = LibraryReadFilter.READ)))
        assertEquals(
            listOf(first.id),
            ids(
                LibraryFilters(
                    read = LibraryReadFilter.UNREAD,
                    favoritesOnly = true,
                    download = LibraryDownloadFilter.DOWNLOADED,
                )
            ),
        )
        assertEquals(
            listOf(second.id),
            ids(LibraryFilters(read = LibraryReadFilter.READ, statuses = setOf("Completed"))),
        )
    }

    @Test
    fun onlyKnownPositiveTotalsCanBeReadOrUnread() {
        val unknown = Manga("weeb:unknown", "Unknown", "", "")
        val zero = Manga("weeb:no-eligible", "No eligible chapters", "", "")
        val fixtures = listOf(unknown, zero, first, second)
        val fixtureCounts = counts + (zero.id to LibraryCount(zero.id, 0, 0))
        fun matching(read: LibraryReadFilter) = filterLibraryTitles(
            fixtures, shelf, fixtureCounts, emptySet(), emptyMap(), LibraryFilters(read = read),
        )
        assertEquals(listOf(second), matching(LibraryReadFilter.READ))
        assertEquals(listOf(first), matching(LibraryReadFilter.UNREAD))
        assertEquals(fixtures, matching(LibraryReadFilter.ALL))
    }

    @Test
    fun legacyDownloadedRouteIncludesOwnedDownloadsWithOrWithoutShelfRows() {
        val collection = LibraryCollection.fromRoute("collection:Downloaded")
        assertEquals(LibraryCollection.DOWNLOADED, collection)
        val unsavedShelf = listOf(Shelf(first.id, saved = true), Shelf(second.id, saved = false))
        assertEquals(
            titles,
            collectionTitles(collection, titles, unsavedShelf, titles.map { it.id }.toSet(), titles.associateBy { it.id }),
        )
        assertEquals(
            listOf(first),
            collectionTitles(LibraryCollection.SAVED, titles, unsavedShelf, titles.map { it.id }.toSet(), titles.associateBy { it.id }),
        )
    }

    @Test
    fun activityOrderDoesNotChangeOwnedTitleOrder() {
        val byId = titles.associateBy { it.id }
        val activityByNewest = listOf(Shelf(third.id, saved = true), Shelf(first.id, saved = true))
        val ownedInTitleOrder = listOf(first, third)
        assertEquals(listOf(third, first), collectionTitles(LibraryCollection.SAVED, ownedInTitleOrder, activityByNewest, emptySet(), byId))
        assertEquals(ownedInTitleOrder, collectionTitles(LibraryCollection.DOWNLOADED, ownedInTitleOrder, activityByNewest, byId.keys, byId))
    }

    @Test
    fun sourceOptionsUseEachTitlesActualSource() {
        assertEquals(listOf("asura", "hive", "mangadex"), librarySourceKeys(titles))
        assertEquals("AsuraScans", librarySourceLabel("asura"))
        assertEquals("HiveToons", librarySourceLabel("hive"))
        assertEquals("MangaDex", librarySourceLabel("mangadex"))
        assertEquals("Local", librarySourceLabel("local"))
        assertEquals("new-source", librarySourceLabel("new-source"))
        assertEquals(listOf(first.id), ids(LibraryFilters(sources = setOf("asura"))))
        assertEquals(listOf(second.id), ids(LibraryFilters(sources = setOf("hive"))))
    }

    @Test
    fun filtersCanBeSavedAndRestored() {
        val original = LibraryFilters(
            download = LibraryDownloadFilter.NOT_DOWNLOADED,
            statuses = setOf("Reading", "On hold"),
            category = "action",
            sources = setOf("asura", "hive"),
            favoritesOnly = true,
            read = LibraryReadFilter.UNREAD,
        )
        val saved = with(LibraryFiltersSaver) {
            androidx.compose.runtime.saveable.SaverScope { true }.save(original)
        }
        val restored = saved?.let { LibraryFiltersSaver.restore(it) }
        assertEquals(original, restored)
    }

    @Test
    fun staleCategoryRemovalKeepsOtherFilters() {
        val filters = LibraryFilters(
            category = "deleted",
            statuses = setOf("Reading"),
            read = LibraryReadFilter.UNREAD,
        )
        val updated = filters.copy(category = null)
        assertNull(updated.category)
        assertEquals(setOf("Reading"), updated.statuses)
        assertEquals(LibraryReadFilter.UNREAD, updated.read)
    }
}
