package app.komori.data

import org.junit.Assert.*
import org.junit.Test

class NavigationStateTest {
    @Test fun compressTabRoundTripsWithoutChangingExistingTabIds() {
        for (tab in 0..5) {
            assertEquals(tab, NavigationState.decode("""{"tab":$tab}""")?.tab)
            val state = NavigationState(tab = tab)
            assertEquals(state, NavigationState.decode(state.encode()))
        }
    }

    @Test fun pendingDestinationsAndReadyFractionRoundTripWithoutChangingLegacyDefaults() {
        val old = NavigationState.decode("""{"title":"title","reader":"release","page":39}""")!!
        assertEquals(ReaderDestination.CHECKPOINT, old.readerDestination)
        assertEquals(39, old.page)
        assertNull(old.readerOffline)
        assertNull(old.readerFraction)
        assertFalse(old.readerCompleteOnly)
        for (destination in ReaderDestination.entries) {
            val state = old.copy(readerDestination = destination, readerOffline = true,
                readerFraction = .25f.takeIf { destination == ReaderDestination.CHECKPOINT }, readerCompleteOnly = true)
            assertEquals(state, NavigationState.decode(state.encode()))
        }
    }

    @Test fun restoresIdentifiersAndFiltersWithoutCachingResultOrImagePayloads() {
        val state = NavigationState(1, "zap", "name", BrowseFilter("Popular", setOf("/tag/one/"), "Author", "/artist/name/", "en", "m"),
            sourceId("zap", "/gallery/1/"), sourceId("zap", "/gallery/1/"), 12,
            Creator(sourceId("zap", "/artist/name/"), "Name", "artist"))
        assertEquals(state, NavigationState.decode(state.encode()))
        assertTrue(state.encode().length < 1024)
    }

    @Test fun damagedOrOversizedStateFallsBackWithoutBreakingLaunch() {
        assertNull(NavigationState.decode("not json"))
        assertNull(NavigationState.decode("x".repeat(32769)))
        assertNull(NavigationState.decode(null))
    }

    @Test fun durableSearchesNeverSilentlyKeepOnlyTwentyTagsOr512QueryCharacters() {
        val tags = (1..20).map { "tag-$it" }.toSet()
        val exact = SavedSearch("one", "My search", NavigationState(tab = 1, source = "mangadex",
            query = "q".repeat(512), filter = BrowseFilter("Title", tags, language = "ja",
                category = "ko", status = "completed", ratings = setOf("safe", "erotica"))))
        assertEquals(exact, savedSearches(savedSearchJson(listOf(exact))).single())
        for (overflow in listOf(exact.navigation.copy(query = exact.navigation.query + "x"),
            exact.navigation.copy(filter = exact.navigation.filter.copy(tags = tags + "tag-21")),
            exact.navigation.copy(filter = exact.navigation.filter.copy(ratings = setOf("a", "b", "c", "d", "e"))))) {
            assertThrows(IllegalArgumentException::class.java) { savedSearchJson(listOf(exact.copy(navigation = overflow))) }
        }
        val compact = NavigationState.decode(exact.navigation.copy(query = "q".repeat(513),
            filter = BrowseFilter(tags = tags + "tag-21")).encode())!!
        assertEquals(512, compact.query.length)
        assertEquals(tags, compact.filter.tags)
    }

    @Test fun oldSavedPayloadsStillReadAndNewOversizedPayloadsFail() {
        val legacy = """[{"id":"legacy","name":"Old","navigation":"{\"tab\":1,\"source\":\"asura\",\"tags\":[\"1\"]}"}]"""
        val row = savedSearches(legacy).single()
        assertEquals(setOf("1"), row.navigation.filter.tags)
        assertEquals(listOf(row), savedSearches(savedSearchJson(listOf(row))))
        val maxQuery = "q".repeat(512)
        val large = row.copy(navigation = row.navigation.copy(query = maxQuery,
            filter = BrowseFilter(tags = setOf("t".repeat(15_000)))))
        assertEquals(large, savedSearches(savedSearchJson(listOf(large))).single())
        assertThrows(IllegalArgumentException::class.java) { savedSearchJson(List(9) { large.copy(id = "large-$it") }) }
        val unreadable = large.copy(navigation = large.navigation.copy(filter = BrowseFilter(tags = setOf("t".repeat(32768)))))
        assertThrows(IllegalArgumentException::class.java) { savedSearchJson(listOf(unreadable)) }
    }
}
