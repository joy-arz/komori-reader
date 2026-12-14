package app.komori

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import app.komori.data.*
import app.komori.ui.*
import coil.imageLoader
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.Protocol
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class OfflineLibraryTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun continueWaitsForDelayedNewChapterInsteadOfRereading() = continueAcrossRefresh("new")
    @Test fun unchangedFeedLeavesCompletionUntilExplicitReadAgain() = continueAcrossRefresh("unchanged")
    @Test fun failedRefreshLeavesCompletionUntouched() = continueAcrossRefresh("failure")
    @Test fun stalledRefreshLeavesCompletionUntouched() = continueAcrossRefresh("timeout")
    @Test fun leavingDetailsCancelsDeferredContinue() = continueAcrossRefresh("back")
    @Test fun unfinishedCachedChapterResumesBeforeRefresh() = continueAcrossRefresh("unfinished")

    private fun continueAcrossRefresh(scenario: String) = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val db = Room.inMemoryDatabaseBuilder(app, LibraryDatabase::class.java).build()
        val book = Manga(UUID.randomUUID().toString(), "Continue fixture", "", "")
        val rows = (1..11).map { n ->
            val id = "${book.id}-$n"
            Chapter(id, book.id, """{"id":"$id","attributes":{"chapter":"$n","pages":2,"translatedLanguage":"en"},"relationships":[{"type":"manga","id":"${book.id}"}]}""")
        }
        val entered = CountDownLatch(1)
        val deliver = CountDownLatch(1)
        val manifests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val feedCalls = AtomicInteger()
        val connected = java.util.concurrent.atomic.AtomicBoolean(true)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            val body = when {
                path == "/manga/${book.id}/feed" -> {
                    feedCalls.incrementAndGet()
                    entered.countDown()
                    check(deliver.await(25, TimeUnit.SECONDS))
                    if (scenario == "failure") throw java.io.IOException("Fixture refresh failure")
                    val feed = if (scenario == "unchanged") rows.take(10) else rows
                    """{"data":[${feed.joinToString(",") { it.json }}],"offset":0,"total":${feed.size}}"""
                }
                path == "/manga/${book.id}" -> """{"data":{"id":"${book.id}","attributes":{"title":{"en":"Continue fixture"}},"relationships":[]}}"""
                path.startsWith("/at-home/server/") -> {
                    manifests.add(path.substringAfterLast('/'))
                    """{"baseUrl":"https://fixture.invalid","chapter":{"hash":"fixture","data":["1.png","2.png"],"dataSaver":["1.png","2.png"]}}"""
                }
                else -> error("Unexpected request $path")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture").body(body.toResponseBody()).build()
        }.build()
        val vm = withContext(Dispatchers.Main) {
            ReaderViewModel(app, null, SavedStateHandle(), Sources(client, client), database = db, online = connected::get,
                discoverySettings = MutableStateFlow(Settings(enabledSources = "mangadex")))
        }
        suspend fun awaitReader(stage: String) {
            val ready = withTimeoutOrNull(5000) { vm.readerReady.first { it } }
            assertNotNull("$stage: reader=${vm.reader.value?.id}, notice=${vm.notice.value}, " +
                "error=${vm.error.value}, readerError=${vm.readerError.value}, status=${vm.chapterStatus.value}",
                ready)
        }
        try {
            db.dao().putManga(book)
            db.dao().putShelf(Shelf(book.id, saved = true, lastRelease = rows[9].id))
            db.dao().putTitlePreferences(TitlePreferences(book.id, language = "en"))
            db.dao().saveFeed(book.id, "en", rows.take(10))
            val completed = rows.take(if (scenario == "unfinished") 9 else 10)
            completed.forEach { db.dao().putProgress(Progress(it.id, book.id, it.release().key, completed = true)) }
            if (scenario == "unfinished")
                db.dao().putProgress(Progress(rows[9].id, book.id, rows[9].release().key, page = 1))
            val initialSession = vm.readerSession.value
            val open = withContext(Dispatchers.Main) { vm.open(book, immediately = true) }
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            if (scenario == "unfinished") {
                awaitReader("Before feed delivery")
                assertEquals(rows[9].id, vm.reader.value?.id)
                assertEquals(1, vm.readerPage.value)
            } else if (scenario == "back") {
                withContext(Dispatchers.Main) { vm.back() }
            } else {
                val early = withTimeoutOrNull(750) { vm.reader.first { it != null } }
                assertNull("Continue must not reread a finished chapter while refresh is pending", early)
            }
            if (scenario != "timeout") deliver.countDown()
            withTimeout(if (scenario == "timeout") 22_000 else 5000) { open.join() }
            if (scenario == "timeout") {
                assertTrue(vm.chapterStatus.value.contains("Refresh failed"))
                deliver.countDown()
            }
            when (scenario) {
                "new", "unfinished" -> {
                    awaitReader("After feed handling")
                    val expected = if (scenario == "new") rows.last().id else rows[9].id
                    assertEquals(expected, vm.reader.value?.id)
                    assertEquals(initialSession + 1, vm.readerSession.value)
                    assertEquals(listOf(expected), manifests.toList())
                }
                "back" -> assertNull(vm.selected.value)
                "failure", "timeout" -> {
                    assertTrue(vm.notice.value.orEmpty().startsWith("Using saved chapters."))
                    assertFalse(vm.notice.value.orEmpty().contains("caught up", ignoreCase = true))
                    assertNull(vm.reader.value)
                }
                else -> {
                    withTimeout(5000) { vm.notice.first { it.orEmpty().contains("caught up", ignoreCase = true) } }
                    assertNull(vm.reader.value)
                }
            }
            if (scenario == "unfinished") {
                connected.set(false)
                withContext(Dispatchers.Main) { vm.closeReader(); vm.open(book, immediately = true) }.join()
                awaitReader("After connectivity drops")
                assertEquals(rows[9].id, vm.reader.value?.id)
                assertEquals(1, vm.readerPage.value)
                assertEquals(1, feedCalls.get())
                assertEquals(listOf(rows[9].id), manifests.toList())
            }
            completed.forEach { assertTrue(db.dao().progress(it.id)?.completed == true) }
            if (scenario == "unchanged") {
                assertTrue(manifests.isEmpty())
                withContext(Dispatchers.Main) { vm.startReading(fromBeginning = true) }.join()
                awaitReader("After explicit Read again")
                assertEquals(rows.first().id, vm.reader.value?.id)
            }
            if (scenario in setOf("back", "failure", "timeout")) assertTrue(manifests.isEmpty())
        } finally {
            deliver.countDown()
            withContext(Dispatchers.Main) { vm.closeReader() }
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    @Test fun downloadedTitleOpensWithoutNetworkAndCoverSurvivesCacheEviction() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val token = UUID.randomUUID().toString()
        val book = Manga(sourceId("demonic", "/manga/offline-$token"), "Offline $token", "Saved complete synopsis", "https://cover.example/$token.png")
        val chapterId = sourceId("demonic", "/reader/offline-$token")
        val row = Chapter(chapterId, book.id, JSONObject().put("id", chapterId).put("attributes", JSONObject().put("chapter", "1").put("pages", -1).put("translatedLanguage", "en"))
            .put("relationships", JSONArray().put(JSONObject().put("type", "manga").put("id", book.id))).toString())
        val calls = AtomicInteger()
        var connected = false
        val catalogEntered = CountDownLatch(1)
        val releaseCatalog = CountDownLatch(1)
        val image = Bitmap.createBitmap(12, 24, Bitmap.Config.ARGB_8888)
        val bytes = java.io.ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        image.recycle()
        val source = Sources(OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            if (chain.request().url.toString() != book.cover) {
                catalogEntered.countDown()
                check(releaseCatalog.await(10, TimeUnit.SECONDS))
                throw java.io.IOException("Offline fixture: catalog unavailable")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(bytes.toResponseBody()).build()
        }.build())
        val vm = withContext(Dispatchers.Main) { ReaderViewModel(app, source, online = { connected }) }
        try {
            app.dao.putManga(book)
            app.dao.putChapters(listOf(row))
            app.dao.putDownload(Download(chapterId, book.id, "Chapter 1", 1, 1, "Complete"))
            chapterDirectory(app, chapterId).mkdirs()
            pageFile(app, chapterId, 0).writeBytes(bytes)
            OfflineTitleAssets.retain(app, book, source)
            assertEquals(1, calls.get())
            assertTrue(OfflineTitleAssets.cover(app, book.id).isFile)
            withContext(Dispatchers.IO) { app.imageLoader.diskCache?.clear() }
            app.imageLoader.memoryCache?.clear()
            assertEquals(OfflineTitleAssets.cover(app, book.id), coverImageRequest(app, book).data)
            withContext(Dispatchers.Main) { vm.open(book, immediately = true) }
            withTimeout(5000) { combine(vm.reader, vm.readerReady) { chapter, ready -> chapter?.id == chapterId && ready }.first { it } }
            assertEquals(chapterId, vm.reader.value?.id)
            assertEquals("Saved complete synopsis", vm.selected.value?.description)
            assertEquals(1, calls.get())
            assertTrue(pageFile(app, chapterId, 0).isFile)
            val previousSession = vm.readerSession.value
            withContext(Dispatchers.Main) { vm.closeReader(); connected = true; vm.open(book, immediately = true) }
            assertTrue(withContext(Dispatchers.IO) { catalogEntered.await(5, TimeUnit.SECONDS) })
            withTimeout(5000) { combine(vm.reader, vm.readerReady, vm.readerSession) { chapter, ready, session ->
                chapter?.id == chapterId && ready && session > previousSession
            }.first { it } }
            assertEquals("Downloaded reading does not wait for the catalog", chapterId, vm.reader.value?.id)
            releaseCatalog.countDown()
            withTimeout(5000) { vm.chapterStatus.first { it.contains("Refresh failed") } }
            assertEquals("Saved complete synopsis", vm.selected.value?.description)
            OfflineTitleAssets.removeIfUnused(app, book.id)
            assertTrue("Other saved chapters still own the cover", OfflineTitleAssets.cover(app, book.id).isFile)
            app.dao.removeDownload(chapterId)
            OfflineTitleAssets.removeIfUnused(app, book.id)
            assertFalse(OfflineTitleAssets.cover(app, book.id).exists())
            assertNotNull("Removing downloads retains reading metadata", app.dao.manga(book.id))
        } finally {
            releaseCatalog.countDown()
            withContext(Dispatchers.Main) { vm.closeReader(); vm.viewModelScope.cancel() }
            app.dao.removeDownload(chapterId)
            OfflineTitleAssets.removeIfUnused(app, book.id)
            chapterDirectory(app, chapterId).deleteRecursively()
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM chapter_index WHERE mangaId = ?", arrayOf(book.id))
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM chapters WHERE mangaId = ?", arrayOf(book.id))
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM shelf WHERE mangaId = ?", arrayOf(book.id))
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM progress WHERE mangaId = ?", arrayOf(book.id))
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM manga WHERE id = ?", arrayOf(book.id))
        }
    }

    @Test fun librariesCanBeCreatedAssignedAndReorderedWithoutLosingTitles() = runBlocking<Unit> {
        val app = compose.activity.application as KomoriApp
        val token = UUID.randomUUID().toString().take(8)
        val vm = withContext(Dispatchers.Main) { ReaderViewModel(app) }
        val book = Manga("library-$token", "Library title $token", "", "")
        val original = app.dao.backupCategories()
        val previousView = app.settings.flow.first()
        var created = emptyList<LibraryCategory>()
        try {
            withContext(Dispatchers.Main) { vm.saveCategory("First $token") }.join()
            withContext(Dispatchers.Main) { vm.saveCategory("Second $token") }.join()
            created = app.dao.backupCategories().filter { it.name.endsWith(token) }
            assertEquals(2, created.size)
            withContext(Dispatchers.Main) { vm.changeCategories(listOf(book.id), mapOf(created[1].id to true), listOf(book)) }.join()
            compose.activity.runOnUiThread { compose.activity.setContent { MaterialTheme { CategoryManagerDialog(vm) { } } } }
            compose.waitUntil(5000) { vm.categories.value.any { it.id == created[1].id } }
            compose.onNode(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.ScrollToIndex))
                .performScrollToNode(hasText("Second $token"))
            compose.onNodeWithText("Second $token").assertIsDisplayed()
            val earlier = compose.onNodeWithContentDescription("Reorder Second $token").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].single { it.label == "Move earlier" }
            compose.runOnUiThread { assertTrue(earlier.action()) }
            withTimeout(5000) { vm.categories.first { rows -> rows.indexOfFirst { it.id == created[1].id } < rows.indexOfFirst { it.id == created[0].id } } }
            assertEquals(created[1].id, app.dao.backupMemberships().single { it.mangaId == book.id }.categoryId)
            assertNotEquals(true, app.dao.shelf(book.id)?.saved)
            app.settings.libraryView("library:", true)
            compose.activity.runOnUiThread { compose.activity.setContent { MaterialTheme { Library(vm) { } } } }
            compose.waitUntil(5000) { compose.onAllNodesWithText(book.title).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("First $token").performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithText(book.title).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithText("Second $token").performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithText(book.title).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText("First $token") and isSelected()).assertDoesNotExist()
            withContext(Dispatchers.Main) { vm.deleteCategory(created[1].id) }.join()
            assertTrue(app.dao.backupMemberships().none { it.mangaId == book.id })
            assertNotEquals(true, app.dao.shelf(book.id)?.saved)
            assertNotNull(app.dao.manga(book.id))
        } finally {
            compose.activity.runOnUiThread { compose.activity.setContent { } }
            withContext(Dispatchers.Main) { vm.viewModelScope.cancel() }
            created.forEach { app.dao.deleteCategory(it.id) }
            original.forEach { app.dao.putCategory(it) }
            app.settings.libraryView(previousView.libraryStart, true)
            app.settings.libraryView(previousView.lastLibraryView)
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM shelf WHERE mangaId = ?", arrayOf(book.id))
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM manga WHERE id = ?", arrayOf(book.id))
        }
    }
}
