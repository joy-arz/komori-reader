package app.komori

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.*
import app.komori.ui.ReaderViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class MangaDexFeedRefreshTest {
    @Test fun incompleteForegroundRefreshPreservesFeedAndUnreadCounts() = runBlocking<Unit> {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        val book = Manga("feed-fixture", "Fixture", "", "")
        val rows = listOf("A", "B", "C", "D").mapIndexed { index, id ->
            Chapter(id, book.id, JSONObject().put("id", id)
                .put("attributes", JSONObject().put("chapter", "${index + 1}")
                    .put("pages", 3).put("translatedLanguage", "en"))
                .put("relationships", JSONArray().put(JSONObject().put("type", "manga").put("id", book.id)))
                .toString())
        }
        val complete = AtomicBoolean(false)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/manga/${book.id}/feed" -> {
                    val offset = request.url.queryParameter("offset")?.toIntOrNull()
                    val batch = when (offset) {
                        0 -> if (complete.get()) rows.drop(1) else rows.take(2)
                        2 -> if (!complete.get()) rows.subList(1, 3) else throw AssertionError("Unexpected second page")
                        else -> throw AssertionError("Unexpected fixture offset: $offset")
                    }
                    JSONObject().put("offset", offset).put("total", if (complete.get()) 3 else 4)
                        .put("data", JSONArray(batch.map { JSONObject(it.json) }))
                }
                "/manga/${book.id}" -> JSONObject().put("data", JSONObject().put("id", book.id)
                    .put("relationships", JSONArray()).put("attributes", JSONObject()
                        .put("title", JSONObject().put("en", book.title))
                        .put("availableTranslatedLanguages", JSONArray().put("en"))))
                else -> throw AssertionError("Unexpected fixture request: ${request.url}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(body.toString().toResponseBody()).build()
        }.build()
        val db = Room.inMemoryDatabaseBuilder(app, LibraryDatabase::class.java).build()
        val vm = withContext(Dispatchers.Main) {
            ReaderViewModel(app, null, SavedStateHandle(), Sources(client, client),
                discoverySettings = MutableStateFlow(Settings(enabledSources = "mangadex")),
                database = db, online = { true })
        }
        try {
            val dao = db.dao()
            val original = rows.filter { it.id != "C" }
            dao.putManga(book)
            dao.putTitlePreferences(TitlePreferences(book.id, language = "en"))
            dao.saveFeed(book.id, "en", original)
            val read = original.first()
            dao.putProgress(Progress(read.id, book.id, read.release().key, completed = true))
            val prior = checkNotNull(dao.feed(book.id, "en"))
            val active = dao.observeActiveChapterKeys().first()
            val counts = dao.observeLibraryCounts("en").first().single()
            assertEquals(3, active.size)
            assertEquals(3, counts.total)
            assertEquals(2, counts.unread)

            withTimeout(10000) { withContext(Dispatchers.Main) { vm.open(book) }.join() }
            assertEquals("Rejected refresh replaced the saved feed", prior, dao.feed(book.id, "en"))
            assertEquals(active, dao.observeActiveChapterKeys().first())
            assertEquals(counts, dao.observeLibraryCounts("en").first().single())
            assertEquals(original.map { it.id }.toSet(), vm.chapters.value.map { it.id }.toSet())
            assertEquals("Saved chapter list · Refresh failed", vm.chapterStatus.value)
            assertTrue(vm.notice.value.orEmpty().startsWith("Using saved chapters."))

            complete.set(true)
            withTimeout(10000) { withContext(Dispatchers.Main) { vm.open(book) }.join() }
            assertEquals("""["B","C","D"]""", dao.feed(book.id, "en")?.releaseIds)
            assertEquals(3, dao.observeLibraryCounts("en").first().single().unread)
            assertEquals(true, dao.progress(read.id)?.completed)
        } finally {
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
