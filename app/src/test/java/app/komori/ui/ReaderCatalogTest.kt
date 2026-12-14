package app.komori.ui

import app.komori.data.ChapterFeed
import app.komori.data.Download
import app.komori.data.activeFeedReleases
import app.komori.domain.Release
import org.junit.Assert.*
import org.junit.Test

class ReaderCatalogTest {
    private fun release(id: String, number: String) =
        Release(id, "title", number, null, "", "en", emptyList(), "", -1)

    @Test fun wildcardSnapshotRetiresHistoricalRowsButAValidCopyMayStillExposeThem() {
        val online = release("online", "1")
        val retained = release("retired", "2")
        val active = activeFeedReleases(listOf(online, retained), listOf(ChapterFeed("title", "*", """["online"]""", 1)))
        val catalog = ReaderCatalog("title", active, listOf(online, retained), offline = false)
        val saved = Download(retained.id, "title", "", 2, 2, "Complete")

        assertEquals(listOf(online, retained.copy(pages = 2, local = true)), catalog.project(listOf(saved)))
        assertEquals(listOf(online), catalog.project(emptyList()))
        assertEquals(listOf(online), catalog.project(listOf(saved.copy(done = 1, state = "Needs repair"))))
    }

    @Test fun mixedCatalogDropsTheOverlayWithoutDiscardingItsSourceRow() {
        val row = release("saved", "1").copy(unavailable = true)
        val catalog = ReaderCatalog("title", listOf(row), listOf(row), offline = false)
        val saved = Download(row.id, "title", "", 2, 2, "Complete")

        assertTrue(catalog.project(listOf(saved)).single().readable)
        assertEquals(listOf(row), catalog.project(emptyList()))
        assertFalse(catalog.project(emptyList()).single().readable)
    }
}
