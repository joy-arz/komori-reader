package app.komori

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.*
import app.komori.domain.Release
import app.komori.ui.ReaderScreen
import app.komori.ui.ReaderViewModel
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ReaderPageInventoryTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun cachedOpeningStillResolvesTheCountBeforeNavigationOrCompletion() = runBlocking<Unit> {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        val id = "inventory-${UUID.randomUUID()}"
        val chapter = Release(id, "$id-title", "1", null, "", "en", emptyList(), "", 2)
        val db = Room.inMemoryDatabaseBuilder(app, LibraryDatabase::class.java).build()
        val bitmap = Bitmap.createBitmap(20, 30, Bitmap.Config.ARGB_8888)
        val bytes = try {
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally { bitmap.recycle() }
        val manifests = AtomicInteger()
        val images = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val settings = app.settings.flow.first()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when {
                request.url.encodedPath == "/at-home/server/$id" -> {
                    manifests.incrementAndGet()
                    """{"baseUrl":"https://fixture.invalid","chapter":{"hash":"fixture","data":["0.png","1.png"],"dataSaver":["0.png","1.png","2.png"]}}""".toResponseBody()
                }
                request.url.host == "fixture.invalid" -> {
                    images.add(request.url.encodedPath)
                    bytes.toResponseBody()
                }
                else -> error("Unexpected fixture request: ${request.url}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture").body(body).build()
        }.build()
        val cache = File(app.cacheDir, "reader/$id-1-true.img")
        val vm = withContext(Dispatchers.Main) {
            ReaderViewModel(app, null, SavedStateHandle(), Sources(client, client), database = db, online = { true })
        }
        try {
            app.settings.set("saver", true)
            app.settings.set("resume", true)
            app.settings.set("webtoon", false)
            app.settings.number("preloadPages", 0)
            cache.parentFile!!.mkdirs()
            cache.writeBytes(bytes)
            db.dao().putProgress(Progress(id, chapter.mangaId, chapter.key, page = 1, scroll = .25f))
            compose.waitUntil(5000) {
                vm.settings.value.let { it.saver && it.resume && !it.webtoon && it.preloadPages == 0 }
            }
            withContext(Dispatchers.Main) { vm.read(chapter, requestedPage = 1) }
            compose.waitUntil(5000) { vm.readerReady.value || vm.readerError.value != null }
            assertNull("Initial inventory failed", vm.readerError.value)
            assertEquals("A feed count must not become the reader's final index", 3, vm.pageCount.value)
            assertEquals(1, vm.readerPage.value)
            assertEquals(.25f, vm.readerScroll.value, .0001f)
            assertEquals(1, manifests.get())
            compose.runOnUiThread { compose.activity.setContent {
                val current by vm.reader.collectAsState()
                MaterialTheme { current?.let { ReaderScreen(vm, it) } }
            } }
            compose.waitUntil(5000) { vm.readerFrame.value?.page == 1 || vm.readerError.value != null }
            assertNull("Cached page failed to load", vm.readerError.value)
            assertTrue(images.isEmpty())
            val show = compose.onNodeWithContentDescription("Reading area").fetchSemanticsNode()
                .config[SemanticsActions.CustomActions].single { it.label == "Show reader controls" }
            compose.runOnIdle { assertTrue(show.action()) }
            compose.onNodeWithText("2 / 3").performClick()
            compose.onNodeWithText("Page (1–3)").assertExists()
            compose.onNodeWithText("Cancel").performClick()
            assertNull(withContext(Dispatchers.Main) { vm.completeRenderedPage(requireNotNull(vm.readerFrame.value)) })
            assertFalse(requireNotNull(db.dao().progress(id)).completed)
            app.settings.set("saver", false)
            compose.waitUntil(5000) { !vm.settings.value.saver }
            withContext(Dispatchers.Main) { vm.page(2) }
            compose.waitUntil(5000) { vm.readerFrame.value?.page == 2 || vm.readerError.value != null }
            assertNull("Third manifest page failed to load", vm.readerError.value)
            assertEquals(listOf("/data-saver/fixture/2.png"), images.toList())
            requireNotNull(withContext(Dispatchers.Main) { vm.completeRenderedPage(requireNotNull(vm.readerFrame.value)) }).join()
            assertTrue(requireNotNull(db.dao().progress(id)).completed)

            withContext(Dispatchers.Main) { vm.read(chapter.copy(pages = 3), requestedPage = 2) }
            compose.waitUntil(5000) { vm.readerReady.value || vm.readerError.value != null }
            assertNull("Original-quality inventory failed", vm.readerError.value)
            assertEquals(2, vm.pageCount.value)
            assertEquals(1, vm.readerPage.value)
            assertEquals(2, manifests.get())
            withContext(Dispatchers.Main) { vm.page(2) } // nonexistent third page is outside jump bounds
            assertEquals(1, vm.readerPage.value)
        } finally {
            compose.runOnUiThread { compose.activity.setContent {}; vm.closeReader() }
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
            app.settings.set("saver", settings.saver)
            app.settings.set("resume", settings.resume)
            app.settings.set("webtoon", settings.webtoon)
            app.settings.number("preloadPages", settings.preloadPages)
            for (page in 0..2) for (saver in listOf(false, true)) File(app.cacheDir, "reader/$id-$page-$saver.img").delete()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun lateManifestCannotChangeANewerSessionOrItsOfflineCount() = runBlocking<Unit> {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        val id = "late-inventory-${UUID.randomUUID()}"
        val remote = Release(id, "$id-title", "1", null, "", "en", emptyList(), "", 3)
        val saved = remote.copy(id = "$id-saved", number = "2", pages = 1)
        val db = Room.inMemoryDatabaseBuilder(app, LibraryDatabase::class.java).build()
        val saver = app.settings.flow.first().saver
        val manifestEntered = CountDownLatch(1)
        val deliver = CountDownLatch(1)
        val manifestReturned = CountDownLatch(1)
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            val request = chain.request()
            check(request.url.encodedPath == "/at-home/server/$id") { "Saved inventory must not fetch a manifest" }
            manifestEntered.countDown()
            check(deliver.await(8, TimeUnit.SECONDS))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body("""{"baseUrl":"https://fixture.invalid","chapter":{"hash":"fixture","data":["0.png"],"dataSaver":["0.png"]}}""".toResponseBody())
                .build().also { manifestReturned.countDown() }
        }.build()
        val vm = withContext(Dispatchers.Main) {
            ReaderViewModel(app, null, SavedStateHandle(), Sources(client, client), database = db, online = { true })
        }
        try {
            withTimeout(5000) { vm.settings.first { it.saver == saver } }
            db.dao().putDownload(Download(saved.id, saved.mangaId, saved.label, 2, 2, "Complete"))
            withContext(Dispatchers.Main) { vm.read(remote) }
            assertTrue(manifestEntered.await(5, TimeUnit.SECONDS))
            assertFalse(vm.readerReady.value)
            assertEquals(0, vm.pageCount.value)
            withContext(Dispatchers.Main) { vm.read(saved, requestedPage = 1) }
            withTimeout(5000) { vm.readerReady.first { it } }
            val session = vm.readerSession.value
            deliver.countDown()
            assertTrue(manifestReturned.await(5, TimeUnit.SECONDS))
            // Await the old shared manifest deterministically without letting speculation change the destination.
            withContext(Dispatchers.Main) { assertEquals(1, vm.resolveChapter(remote, speculative = true).pages) }
            assertEquals(1, calls.get())
            assertEquals(session, vm.readerSession.value)
            assertEquals(saved.id, vm.reader.value?.id)
            assertEquals(2, vm.pageCount.value)
            assertEquals(1, vm.readerPage.value)
            assertNull(db.dao().progress(remote.id))
            assertFalse(requireNotNull(db.dao().progress(saved.id)).completed)
        } finally {
            deliver.countDown()
            withContext(Dispatchers.Main) { vm.closeReader() }
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
