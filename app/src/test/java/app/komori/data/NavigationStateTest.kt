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
}
