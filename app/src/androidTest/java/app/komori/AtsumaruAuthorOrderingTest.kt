package app.komori

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.AtsumaruSource
import app.komori.data.AuthorBaseline
import app.komori.data.AuthorRefreshResult
import app.komori.data.Creator
import app.komori.data.CreatorSnapshot
import app.komori.data.DiscoveryAccess
import app.komori.data.DiscoveryDenied
import app.komori.data.LibraryDatabase
import app.komori.data.Settings
import app.komori.data.SourceRequestContext
import app.komori.data.refreshScheduledAuthorCatalog
import app.komori.data.sourceId
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AtsumaruAuthorOrderingTest {
    @Test fun regularCatalogRebaselinesSilentlyThenAnnouncesNewWork() = runBlocking {
        checkScheduledOrdering("atsu", "atsuadult")
    }

    @Test fun adultCatalogRebaselinesSilentlyThenAnnouncesNewWork() = runBlocking {
        checkScheduledOrdering("atsuadult", "atsu")
    }

    private suspend fun checkScheduledOrdering(key: String, siblingKey: String) {
        val adult = key == "atsuadult"
        val creator = Creator(sourceId(key, "/author/$authorId"), authorName, "author")
        val sibling = creator.copy(id = sourceId(siblingKey, "/author/$authorId"))
        val popular = "legacy-popular"
        val older = "older-unseen"
        val oldest = "oldest-unseen"
        val new = "new-low-view"
        val otherCatalog = "other-catalog"
        fun titleId(native: String) = sourceId(key, "/manga/$native")

        val firstPage = listOf(
            document(popular, adult, dateAdded = 300, views = 9_000),
            document(otherCatalog, !adult, dateAdded = 250, views = 4_000),
            document(older, adult, dateAdded = 200, views = 800),
            document(oldest, adult, dateAdded = 100, views = 600),
        )
        val secondPage = listOf(document(new, adult, dateAdded = 400, views = 1)) + firstPage
        val responses = ConcurrentLinkedQueue(listOf(searchResponse(firstPage), searchResponse(secondPage)))
        val requests = ConcurrentLinkedQueue<Request>()
        val fixtureCookie = "atsu_fixture_session=verified"
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                // Represent a verified session without touching WebView or persistent cookies.
                chain.proceed(chain.request().newBuilder().header("Cookie", fixtureCookie).build())
            }
            .addInterceptor { chain ->
                val request = chain.request()
                requests.add(request)
                // This interceptor terminates every call; even an unexpected request cannot reach the network.
                if (request.url.encodedPath != "/collections/manga/documents/search" ||
                    request.header("Cookie") != fixtureCookie
                ) throw IOException("Unexpected Atsumaru fixture request: ${request.url}")
                val body = responses.poll() ?: throw IOException("Unexpected extra Atsumaru browse")
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                    .message("Fixture").body(body.toResponseBody()).build()
            }
            .build()
        val source = AtsumaruSource(key, client)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        try {
            withTimeout(15_000) {
                val dao = database.dao()
                // Seed the old, string-only inventory, not a baseline produced by the new worker.
                val legacy = CreatorSnapshot(creator.id, JSONArray().put(titleId(popular)).toString(), 1)
                val siblingLegacy = CreatorSnapshot(sibling.id,
                    JSONArray().put(sourceId(siblingKey, "/manga/$popular")).toString(), 1)
                dao.putCreator(creator)
                dao.putCreator(sibling)
                dao.putCreatorSnapshot(legacy)
                dao.putCreatorSnapshot(siblingLegacy)

                // Disabled regular source, or enabled adult source without adult consent.
                val settings = MutableStateFlow(Settings(enabledSources = if (adult) key else siblingKey))
                val access = DiscoveryAccess(settings)
                suspend fun refresh() = refreshScheduledAuthorCatalog(database, access, creator) { filter ->
                    source.browse("", 1, filter, creator)
                }
                try {
                    refresh()
                    fail("Expected discovery to be denied for $key")
                } catch (_: DiscoveryDenied) { }
                assertTrue(requests.isEmpty())
                assertEquals(legacy, dao.creatorSnapshot(creator.id))

                settings.value = Settings(enabledSources = "$key,$siblingKey", adultSourcesConfirmed = true)
                assertEquals(AuthorRefreshResult.FULL, refresh())
                val firstRequest = requests.single()
                val firstUpdates = dao.observeLibraryUpdates().first()
                assertTrue(
                    "$key should silently baseline older works (sort_by=${firstRequest.url.queryParameter("sort_by")}): $firstUpdates",
                    firstUpdates.isEmpty(),
                )
                assertNewestRequest(firstRequest, key)
                val baseline = AuthorBaseline.decode(checkNotNull(dao.creatorSnapshot(creator.id)).titleIds)
                assertEquals(1, baseline.revision)
                assertEquals(setOf(titleId(popular), titleId(older), titleId(oldest)), baseline.known)
                val olderWork = checkNotNull(dao.manga(titleId(older)))
                assertEquals(creator.id, JSONArray(olderWork.creatorsJson).getJSONObject(0).getString("id"))

                assertEquals(AuthorRefreshResult.FULL, refresh())
                assertEquals(2, requests.size)
                assertNewestRequest(requests.last(), key)
                val alert = dao.observeLibraryUpdates().first().single()
                assertEquals(titleId(new), alert.mangaId)
                assertEquals(creator.id, alert.releaseId)
                assertEquals("author", alert.kind)
                assertFalse(alert.seen)
                assertEquals(siblingLegacy, dao.creatorSnapshot(sibling.id))
                assertNull(dao.manga(titleId(otherCatalog)))
                assertNull(dao.manga(sourceId(siblingKey, "/manga/$new")))
            }
        } finally {
            database.close()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    private fun assertNewestRequest(request: Request, key: String) {
        assertEquals(key, request.tag(SourceRequestContext::class.java)?.key)
        assertEquals("1", request.url.queryParameter("page"))
        assertEquals("$key scheduled author sort", "dateAdded:desc", request.url.queryParameter("sort_by"))
        val filters = checkNotNull(request.url.queryParameter("filter_by"))
        assertTrue(filters.contains("authors:=`$authorName`"))
        assertTrue(filters.contains(if (key == "atsuadult") "isAdult:=true" else "isAdult:=false"))
    }

    private fun document(id: String, adult: Boolean, dateAdded: Int, views: Int) = JSONObject()
        .put("id", id).put("title", id).put("isAdult", adult).put("medium", "Comic")
        .put("dateAdded", dateAdded).put("views", views)
        .put("authors", JSONArray().put(JSONObject().put("id", authorId).put("name", authorName).put("type", "Author")))

    private fun searchResponse(documents: List<JSONObject>) = JSONObject()
        .put("hits", JSONArray(documents.map { JSONObject().put("document", it) }))
        .put("found", documents.size).toString()

    private companion object {
        const val authorId = "ordering-author"
        const val authorName = "Ordering Fixture Author"
    }
}
