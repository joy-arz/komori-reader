package app.komori

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.BrowsePage
import app.komori.data.AuthorRefreshResult
import app.komori.data.AuthorCheckRotation
import app.komori.data.AuthorRequestOrder
import app.komori.data.CreatorSnapshot
import app.komori.data.Creator
import app.komori.data.DiscoveryAccess
import app.komori.data.LibraryDatabase
import app.komori.data.Manga
import app.komori.data.Settings
import app.komori.data.refreshAuthorCatalog
import app.komori.data.sourceId
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthorSnapshotRaceTest {
    @Test fun lateRefreshKeepsNewerSnapshotAndSeenUpdatesButAddsDistinctWork() = runBlocking {
        withFollowedAuthor {
            val known = title(1)
            val shared = title(2)
            val newerOnly = title(3)
            val slowerOnly = title(4)
            refresh { page(known) }
            assertSnapshotContains(known)
            assertTrue(updates().isEmpty())

            coroutineScope {
                val stalePage = PendingPage()
                val older = async { refresh(browse = stalePage::browse) }
                stalePage.started.await()

                refresh { page(newerOnly, shared, known) }
                assertSnapshotContains(known, shared, newerOnly)
                assertEquals(setOf(shared.id, newerOnly.id), updates().map { it.mangaId }.toSet())
                dao.markUpdatesSeen(shared.id)
                val sharedSeen = updates().single { it.mangaId == shared.id }
                assertTrue(sharedSeen.seen)

                stalePage.response.complete(page(slowerOnly, shared, known))
                older.await()

                val after = updates().associateBy { it.mangaId }
                assertEquals("The slower refresh must not replay a seen notification", sharedSeen, after[shared.id])
                assertEquals(setOf(shared.id, newerOnly.id, slowerOnly.id), after.keys)
                assertFalse(after.getValue(slowerOnly.id).seen)
                assertEquals(slowerOnly, dao.manga(slowerOnly.id))
                assertSnapshotContains(known, shared, newerOnly, slowerOnly)
                assertEquals("The late first page must not reorder the newer catalog",
                    listOf(newerOnly.id, shared.id, known.id, slowerOnly.id), snapshotIds())
            }
        }
    }

    @Test fun unfollowWhileBrowseIsPendingDiscardsItsPublication() = runBlocking {
        withFollowedAuthor {
            val known = title(1)
            val unpublished = title(2)
            refresh { page(known) }
            assertSnapshotContains(known)

            coroutineScope {
                val pending = PendingPage()
                val refreshJob = async { refresh(browse = pending::browse) }
                pending.started.await()

                dao.removeCreator(creator.id)
                val snapshotAfterUnfollow = dao.creatorSnapshot(creator.id)
                pending.response.complete(page(unpublished, known))
                refreshJob.await()

                assertTrue(dao.observeCreators().first().isEmpty())
                assertEquals(snapshotAfterUnfollow, dao.creatorSnapshot(creator.id))
                assertNull(dao.manga(unpublished.id))
                assertTrue(updates().isEmpty())
            }
        }
    }

    @Test fun secondFirstCheckFetchesAgainstTheEstablishedBaseline() = runBlocking<Unit> {
        withFollowedAuthor {
            val known = title(1)
            val genuinelyNew = title(2)
            coroutineScope {
                val firstPage = PendingPage()
                val first = async { refresh(browse = firstPage::browse) }
                firstPage.started.await()
                val secondPage = PendingPage()
                val second = async { refresh(browse = secondPage::browse) }
                assertNull("A second baseline fetch must wait",
                    withTimeoutOrNull(250) { secondPage.started.await() })
                firstPage.response.complete(page(known))
                assertEquals(AuthorRefreshResult.FULL, first.await())
                secondPage.started.await()
                secondPage.response.complete(page(genuinelyNew, known))
                assertEquals(AuthorRefreshResult.FULL, second.await())
                assertEquals(listOf(genuinelyNew.id), updates().map { it.mangaId })
            }
        }
    }

    @Test fun evictedBaselineTailIsNotAnnouncedByTheOlderResponse() = runBlocking<Unit> {
        withFollowedAuthor {
            val previous = (1..512).map(::title)
            val tail = previous.last()
            val genuinelyNew = title(513)
            dao.putCreatorSnapshot(CreatorSnapshot(creator.id, JSONArray(previous.map { it.id }).toString(), 1))
            coroutineScope {
                val earlierPage = PendingPage()
                val earlier = async { refresh(browse = earlierPage::browse) }
                earlierPage.started.await()
                refresh { page(genuinelyNew) }
                assertFalse(tail.id in snapshotIds())
                earlierPage.response.complete(page(tail))
                assertEquals(AuthorRefreshResult.SUPERSEDED, earlier.await())
                assertEquals(listOf(genuinelyNew.id), updates().map { it.mangaId })
            }
        }
    }

    @Test fun newerFullRefreshSetsOrderingAfterAnOlderPartialRefresh() = runBlocking<Unit> {
        withFollowedAuthor {
            val known = title(1)
            val partialOnly = title(2)
            val verifiedLater = title(3)
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val rotation = AuthorCheckRotation(context)
            refresh { page(known) }
            try {
                coroutineScope {
                    val firstPage = PendingPage()
                    lateinit var firstOrder: AuthorRequestOrder
                    val first = async { refresh(onRequest = { firstOrder = it }, browse = firstPage::browse) }
                    firstPage.started.await()
                    val secondPage = PendingPage()
                    lateinit var secondOrder: AuthorRequestOrder
                    val second = async { refresh(onRequest = { secondOrder = it }, browse = secondPage::browse) }
                    secondPage.started.await()
                    firstPage.response.complete(page(partialOnly, known).copy(incompleteMetadata = listOf(verifiedLater)))
                    assertEquals(AuthorRefreshResult.PARTIAL, first.await())
                    rotation.attempted(creator.id, false, now = 100, order = firstOrder)
                    assertTrue(rotation.candidates(listOf(creator), 101).isEmpty())
                    secondPage.response.complete(page(verifiedLater, known))
                    assertEquals(AuthorRefreshResult.FULL, second.await())
                    rotation.attempted(creator.id, true, now = 101, order = secondOrder)
                    rotation.attempted(creator.id, false, now = 102, order = firstOrder)
                    assertEquals(listOf(creator), rotation.candidates(listOf(creator), 103))
                    assertEquals(listOf(verifiedLater.id, known.id, partialOnly.id), snapshotIds())
                    assertEquals(setOf(partialOnly.id, verifiedLater.id), updates().map { it.mangaId }.toSet())
                }
            } finally {
                context.getSharedPreferences("author-check-rotation", 0).edit().apply {
                    listOf("attempt", "due", "failures", "process", "sequence").forEach { remove("$it:${creator.id}") }
                }.apply()
            }
        }
    }

    @Test fun unresolvedCreatorTitlesDoNotBecomeFalseNewWorks() = runBlocking {
        checkFirstBaseline { unresolved ->
            copy(incompleteCreatorTitles = listOf(unresolved), orderingIds = listOf(titles.single().id, unresolved.id))
        }
    }

    @Test fun unresolvedMetadataDoesNotBecomeFalseNewWorks() = runBlocking {
        checkFirstBaseline { unresolved ->
            copy(incompleteMetadata = listOf(unresolved), orderingIds = listOf(titles.single().id, unresolved.id))
        }
    }

    @Test fun knownSeenRowsStaySeenEvenAfterTheyFallOutOfTheSnapshot() = runBlocking<Unit> {
        withFollowedAuthor {
            val old = title(4)
            refresh { page(title(1)) }
            val previous = app.komori.data.LibraryUpdate(old.id, creator.id, "Already reviewed", 12L, "author", seen = true)
            dao.putLibraryUpdates(listOf(previous))
            refresh { page(old) }
            assertEquals(listOf(previous), updates())
            assertEquals(old, dao.manga(old.id))
        }
    }

    private suspend fun checkFirstBaseline(partial: BrowsePage.(Manga) -> BrowsePage) = withFollowedAuthor {
        val verified = title(1)
        val unresolved = title(2)
        val genuinelyNew = title(3)
        refresh { page(verified).partial(unresolved) }
        assertSnapshotContains(verified)
        assertTrue(updates().isEmpty())

        // Recovery and a genuinely new release share the same response. Only the latter is new work.
        refresh { page(genuinelyNew, verified, unresolved) }
        assertSnapshotContains(verified, unresolved, genuinelyNew)
        assertEquals(unresolved, dao.manga(unresolved.id))
        val published = updates()
        assertEquals("Only the genuinely new work should be announced", listOf(genuinelyNew.id), published.map { it.mangaId })
        val update = published.single()
        assertEquals(creator.id, update.releaseId)
        assertEquals("author", update.kind)
        assertFalse(update.seen)
    }

    private suspend fun withFollowedAuthor(test: suspend Fixture.() -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        try {
            withTimeout(15_000) {
                val fixture = Fixture(database)
                fixture.dao.putCreator(fixture.creator)
                fixture.test()
            }
        } finally {
            database.close()
        }
    }

    private class Fixture(private val database: LibraryDatabase) {
        val dao = database.dao()
        val creator = Creator(sourceId("imhentai", "/artist/fixture-${UUID.randomUUID()}/"), "Fixture Author", "author")
        private val access = DiscoveryAccess(MutableStateFlow(Settings(enabledSources = "imhentai", adultSourcesConfirmed = true)))

        fun title(number: Int) = Manga(sourceId("imhentai", "/gallery/$number/"), "Work $number", "", "")
        fun page(vararg titles: Manga) = BrowsePage(titles.toList(), hasMore = false)

        suspend fun refresh(onRequest: (AuthorRequestOrder) -> Unit = {}, browse: suspend () -> BrowsePage) =
            refreshAuthorCatalog(database, access, creator, onRequest = onRequest, browse = browse)

        suspend fun updates() = dao.observeLibraryUpdates().first()

        suspend fun snapshotIds(): List<String> {
            val snapshot = checkNotNull(dao.creatorSnapshot(creator.id)) { "Expected an author snapshot" }
            val ids = JSONArray(snapshot.titleIds)
            return (0 until ids.length()).mapNotNull { ids.opt(it) as? String }
        }

        suspend fun assertSnapshotContains(vararg titles: Manga) {
            val entries = snapshotIds().toSet()
            for (title in titles) {
                assertTrue("The author snapshot must retain ${title.title}", title.id in entries)
            }
        }
    }

    private class PendingPage {
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<BrowsePage>()

        suspend fun browse(): BrowsePage {
            started.complete(Unit)
            return response.await()
        }
    }
}
