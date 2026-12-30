package app.komori

import android.graphics.Bitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.*
import app.komori.ui.ReaderViewModel
import app.komori.ui.detailReadingAction
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PartialOfflineRefreshTest {
    @Test fun offlineContinueNeverReplacesAnUnfinishedPartialVisitWithACompletedChapter() = runBlocking<Unit> {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        val book = Manga(UUID.randomUUID().toString(), "Continue fixture", "", "")
        val rows = (1..2).map { n ->
            val id = "${book.id}-$n"
            Chapter(id, book.id, """{"id":"$id","attributes":{"chapter":"$n","translatedLanguage":"en","pages":2},"relationships":[{"type":"manga","id":"${book.id}"}]}""")
        }
        val complete = Download(rows[0].id, book.id, "First", 2, 2, "Complete")
        val partial = Download(rows[1].id, book.id, "Second", 2, 1, "Paused")
        val finished = Progress(complete.releaseId, book.id, rows[0].release().key, 1, true)
        val current = Progress(partial.releaseId, book.id, rows[1].release().key, 0, false, .25f)
        val visit = Shelf(book.id, saved = true, lastRelease = partial.releaseId, touched = 123)
        val client = okhttp3.OkHttpClient.Builder().addInterceptor { error("Offline means no network") }.build()
        val vm = withContext(Dispatchers.Main) { ReaderViewModel(app, Sources(client, client), online = { false }) }
        try {
            app.dao.putManga(book)
            app.dao.putShelf(visit)
            app.dao.saveFeed(book.id, "en", rows)
            app.dao.putProgress(finished)
            app.dao.putProgress(current)
            val copies = listOf(complete, partial)
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            try {
                for (copy in copies) {
                    chapterDirectory(app, copy.releaseId).mkdirs()
                    repeat(copy.done) { index ->
                        pageFile(app, copy.releaseId, index).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                    app.dao.putDownload(copy)
                }
            } finally { bitmap.recycle() }
            withContext(Dispatchers.Main) { vm.open(book, immediately = true) }.join()
            withTimeout(5000) { vm.notice.first { it?.contains("No unread complete") == true } }
            assertNull(vm.reader.value)
            withContext(Dispatchers.Main) { vm.readOffline(partial, chooseStart = true) }.join()
            assertNull(vm.reader.value)
            assertEquals(visit, app.dao.shelf(book.id))
            assertEquals(finished, app.dao.progress(complete.releaseId))
            assertEquals(current, app.dao.progress(partial.releaseId))
            val action = withContext(Dispatchers.Main) {
                detailReadingAction(vm.startCandidates(copies), visit.lastRelease, setOf(finished.chapterKey))
            }
            assertEquals("Read again", action?.label)
            withContext(Dispatchers.Main) { vm.startReading(requireNotNull(action).fromBeginning) }.join()
            withTimeout(5000) { vm.readerReady.first { it } }
            assertEquals(complete.releaseId, vm.reader.value?.id)
            assertEquals(0, vm.readerPage.value)
            assertFalse(app.dao.progress(complete.releaseId)!!.completed)
        } finally {
            withContext(Dispatchers.Main) { vm.closeReader() }
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            rows.forEach { app.dao.removeDownload(it.id); chapterStorageRoot(app, it.id).deleteRecursively() }
            for (table in listOf("progress", "shelf", "chapter_feeds", "chapter_index", "chapters", "manga")) {
                val column = if (table == "manga") "id" else "mangaId"
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM $table WHERE $column = ?", arrayOf(book.id))
            }
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun downloadedContinueSkipsPartialButExplicitOpenFindsItsIntactPage() = runBlocking<Unit> {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        val title = Manga(UUID.randomUUID().toString(), "Downloaded routes fixture", "", "")
        val rows = (1..4).map { number ->
            val id = "${title.id}-$number"
            Chapter(id, title.id, JSONObject().put("id", id)
                .put("attributes", JSONObject().put("chapter", "$number").put("translatedLanguage", "en").put("pages", -1)
                    .put("isUnavailable", number == 2))
                .put("relationships", JSONArray().put(JSONObject().put("type", "manga").put("id", title.id))).toString())
        }
        val partial = Download(rows[0].id, title.id, "Chapter 1", 3, 1, "Paused")
        val complete = Download(rows[1].id, title.id, "Chapter 2", 1, 1, "Complete")
        val client = okhttp3.OkHttpClient.Builder().addInterceptor { error("Offline entry must not make a request") }.build()
        val source = Sources(client, client)
        val state = SavedStateHandle()
        val vm = withContext(Dispatchers.Main) { ReaderViewModel(app, null, state, source, online = { false }) }
        var restored: ReaderViewModel? = null
        var restoredPending: ReaderViewModel? = null
        try {
            app.dao.putManga(title)
            app.dao.putTitlePreferences(TitlePreferences(title.id, language = "en"))
            app.dao.saveFeed(title.id, "en", rows)
            app.dao.saveFeed(title.id, "en", rows.take(3))
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            try {
                for ((download, index) in listOf(partial to 2, complete to 0)) {
                    chapterDirectory(app, download.releaseId).mkdirs()
                    pageFile(app, download.releaseId, index).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    app.dao.putDownload(download)
                }
            } finally { bitmap.recycle() }
            withContext(Dispatchers.Main) { vm.readOffline(partial, chooseStart = true) }.join()
            withTimeout(5000) { vm.readerReady.first { it } }
            assertEquals("Automatic offline reading must prefer a complete copy", complete.releaseId, vm.reader.value?.id)

            val holding = CompletableDeferred<Unit>()
            val unlock = CompletableDeferred<Unit>()
            val lock = launch(Dispatchers.IO) {
                ChapterFiles.locked(complete.releaseId) { holding.complete(Unit); unlock.await() }
            }
            try {
                withTimeout(5000) { holding.await() }
                val pending = withContext(Dispatchers.Main) { vm.closeReader(); vm.readOffline(partial, chooseStart = true) }
                withTimeout(5000) { pending.join() }
                val encoded = withContext(Dispatchers.Main) { requireNotNull(state.get<String>("navigation")) }
                assertFalse(vm.readerReady.value)
                assertTrue(NavigationState.decode(encoded)?.readerCompleteOnly == true)
                withContext(Dispatchers.Main) { vm.closeReader() }
                app.dao.putDownload(complete.copy(total = 2, state = "Needs repair"))
                val model = withContext(Dispatchers.Main) {
                    ReaderViewModel(app, null, SavedStateHandle(mapOf("navigation" to encoded)), source, online = { false })
                }
                restoredPending = model
                val error = withTimeout(5000) { model.readerError.first { it != null } }
                assertTrue(error.orEmpty().contains("no longer complete"))
                assertFalse(model.readerReady.value)
                app.dao.putDownload(complete)
            } finally {
                unlock.complete(Unit)
                lock.join()
            }

            withContext(Dispatchers.Main) { vm.readOffline(partial) }.join()
            withTimeout(5000) { vm.readerReady.first { it } }
            assertEquals(partial.releaseId, vm.reader.value?.id)
            assertEquals("An explicit partial open starts at the first intact page", 2, vm.readerPage.value)
            assertEquals("Paused", app.dao.download(partial.releaseId)?.state)
            withContext(Dispatchers.Main) { vm.closeReader(); vm.open(title, immediately = true) }.join()
            withTimeout(5000) { vm.readerReady.first { it } }
            assertEquals(complete.releaseId, vm.reader.value?.id)
            withContext(Dispatchers.Main) {
                vm.closeReader()
                vm.updatesVisible.value = true
                vm.openLibraryUpdate(LibraryUpdate(title.id, complete.releaseId, "Chapter 2", 0))
            }.join()
            withTimeout(5000) { vm.readerReady.first { it } }
            assertEquals(1, vm.pageCount.value)
            assertEquals(complete.releaseId, vm.reader.value?.id)
            withContext(Dispatchers.Main) { vm.closeReader(); vm.back() }
            assertTrue("Back restores Updates", vm.updatesVisible.value)

            val snapshot = NavigationState(title = title.id, reader = complete.releaseId, readerOffline = false)
            val model = withContext(Dispatchers.Main) {
                ReaderViewModel(app, null, SavedStateHandle(mapOf("navigation" to snapshot.encode())), source, online = { true })
            }
            restored = model
            withTimeout(5000) { model.readerReady.first { it } }
            assertEquals(rows.take(3).map { it.id }.toSet(), model.chapters.value.map { it.id }.toSet())
            assertEquals(rows[2].id, model.nextChapter(requireNotNull(model.reader.value))?.id)
            withContext(Dispatchers.Main) { model.closeReader() }
            app.dao.removeDownload(complete.releaseId)
            withTimeout(5000) { model.chapters.first { list -> list.any { it.id == complete.releaseId && !it.local && it.pages == -1 } } }
            app.dao.putDownload(complete)
            withTimeout(5000) { model.chapters.first { list -> list.any { it.id == complete.releaseId && it.local && it.pages == 1 } } }
            val overlaid = model.chapters.value.single { it.id == complete.releaseId }
            withContext(Dispatchers.Main) { model.read(overlaid) }
            withTimeout(5000) { model.readerReady.first { it } }
            assertEquals("A complete copy can open even when the feed marks the release unavailable", 1, model.pageCount.value)
            assertTrue(pageFile(app, complete.releaseId, 0).delete())
            val missing = runCatching { model.pageFileFor(requireNotNull(model.reader.value), 0) }.exceptionOrNull()
            assertTrue("Missing saved page must offer Repair, without an unavailable source request: $missing",
                missing?.message.orEmpty().contains("Repair the download"))
        } finally {
            for (model in listOfNotNull(vm, restored, restoredPending)) {
                withContext(Dispatchers.Main) { model.closeReader() }
                model.viewModelScope.coroutineContext.job.cancelAndJoin()
            }
            rows.forEach { app.dao.removeDownload(it.id); chapterStorageRoot(app, it.id).deleteRecursively() }
            for (table in listOf("progress", "shelf", "chapter_feeds", "chapter_index", "chapter_preferences", "chapters", "manga")) {
                val column = if (table == "manga") "id" else "mangaId"
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM $table WHERE $column = ?", arrayOf(title.id))
            }
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun refreshingPartialOfflineReleaseDoesNotRequireAnOnlineManifest() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        val book = UUID.randomUUID().toString()
        val id = UUID.randomUUID().toString()
        val chapter = Chapter(id, book, JSONObject().put("id", id)
            .put("attributes", JSONObject().put("chapter", "1").put("translatedLanguage", "en").put("pages", 3))
            .put("relationships", JSONArray().put(JSONObject().put("type", "manga").put("id", book))).toString())
        val vm = withContext(Dispatchers.Main) { ReaderViewModel(app) }
        try {
            app.dao.putManga(Manga(book, "Partial offline fixture", "", ""))
            app.dao.putDownload(Download(id, book, "Chapter 1", 3, 1, "Needs repair"))
            chapterDirectory(app, id).mkdirs()
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            pageFile(app, id, 1).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            val retained = pageFile(app, id, 1).readBytes()
            withContext(Dispatchers.Main) { vm.read(chapter.release().copy(local = true), requestedPage = 1) }
            withTimeout(5000) { while (!vm.readerReady.value) delay(25) }
            val session = vm.readerSession.value
            withContext(Dispatchers.Main) { vm.refreshReader() }
            withTimeout(5000) { while (vm.readerSession.value <= session || !vm.readerReady.value) delay(25) }
            assertEquals(1, vm.readerPage.value)
            assertTrue(vm.reader.value!!.local)
            assertArrayEquals(retained, pageFile(app, id, 1).readBytes())
            assertFalse(repairMarker(app, id, 1).exists())
            assertEquals("Needs repair", app.dao.download(id)!!.state)
        } finally {
            withContext(Dispatchers.Main) { vm.closeReader(); vm.viewModelScope.cancel() }
            vm.viewModelScope.coroutineContext[Job]?.join()
            chapterDirectory(app, id).deleteRecursively()
            app.dao.removeDownload(id); app.dao.resetProgress(book)
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM shelf WHERE mangaId = ?", arrayOf(book))
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM manga WHERE id = ?", arrayOf(book))
        }
    }
}
