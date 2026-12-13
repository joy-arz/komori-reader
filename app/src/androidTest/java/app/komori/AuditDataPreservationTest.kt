package app.komori

import android.graphics.Bitmap
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.*
import app.komori.domain.Release
import app.komori.ui.ReaderViewModel
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AuditDataPreservationTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp

    @Test fun corruptPreferencesCanFallBackWithoutWritingDefaultsOrEnablingSources() = runBlocking {
        var updateAttempts = 0
        val corrupt = object : DataStore<Preferences> {
            override val data = flow<Preferences> { throw CorruptionException("Fixture corrupt preferences") }
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                updateAttempts++
                throw CorruptionException("Fixture corrupt preferences")
            }
        }
        val settings = SettingsStore(app, preferences = corrupt).flow.first()
        assertTrue(settings.preferencesUnavailable)
        assertTrue(enabledSourceOrder(settings).isEmpty())
        assertFalse(settings.adultSourcesConfirmed)
        assertFalse(settings.autoUpdateDownload)
        assertEquals(0, updateAttempts)
    }

    @Test fun sparseShelfActionsPreserveMetadataPositionsAndHistory() = runBlocking {
        val id = UUID.randomUUID().toString()
        val chapter = "$id-audit-chapter"
        val stored = Manga(id, "Detailed fixture", "Retained description", "https://example.invalid/cover",
            tagsJson = """[{"name":"Fantasy","type":"tag","id":"fantasy"}]""")
        val sparse = Manga(id, stored.title, "", "")
        val checkpoint = Progress(chapter, id, "$id|en|?|1", 3, true, .25f)
        val vm = withContext(Dispatchers.Main) { ReaderViewModel(app) }
        try {
            app.dao.putManga(stored)
            app.dao.putShelf(Shelf(id, saved = true, lastRelease = chapter, status = "Completed"))
            app.dao.putProgress(checkpoint)
            for (action in listOf("Like", "Unlike", "Save", "Mark unread")) {
                withContext(Dispatchers.Main) { vm.batchTitles(listOf(sparse), action) }.join()
                assertEquals(stored, app.dao.manga(id))
            }
            assertEquals(checkpoint.copy(completed = false), app.dao.progress(chapter))
            assertEquals(chapter, app.dao.shelf(id)?.lastRelease)
            assertEquals("Reading", app.dao.shelf(id)?.status)
        } finally {
            withContext(Dispatchers.Main) { vm.viewModelScope.cancel() }
            app.dao.resetProgress(id)
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM shelf WHERE mangaId = ?", arrayOf(id))
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM manga WHERE id = ?", arrayOf(id))
        }
    }

    @Test fun decoderRetryDoesNotQuarantineLocalPages() = runBlocking {
        val id = sourceId("local", "/chapter/${UUID.randomUUID()}/")
        val release = Release(id, id, "1", null, "", "en", emptyList(), "", 1, local = true)
        val vm = withContext(Dispatchers.Main) { ReaderViewModel(app) }
        val directory = chapterDirectory(app, id)
        try {
            directory.mkdirs()
            val file = pageFile(app, id, 0)
            val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
            try { file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            finally { bitmap.recycle() }
            writePageDigest(file)
            val original = imageDigest(file)
            app.dao.putDownload(Download(id, id, "Local", 1, 1, "Complete"))
            vm.invalidateCachedPage(release, 0)
            assertEquals(file, vm.pageFileFor(release, 0))
            assertEquals(original, imageDigest(file))
            assertFalse(repairMarker(app, id, 0).exists())
            assertEquals("Complete", app.dao.download(id)?.state)
        } finally {
            withContext(Dispatchers.Main) { vm.viewModelScope.cancel() }
            app.dao.removeDownload(id)
            directory.deleteRecursively()
        }
    }

    @Test fun markingSelectedChaptersUnreadRetainsPositionsAcrossAlternateReleases() = runBlocking<Unit> {
        val id = UUID.randomUUID().toString()
        val release = Release("$id-first", id, "1", null, "", "en", emptyList(), "", 6)
        val sameChapter = Progress("$id-alt", id, release.key, 4, completed = true, scroll = .65f)
        val vm = withContext(Dispatchers.Main) { ReaderViewModel(app) }
        try {
            app.dao.putProgress(sameChapter)
            withContext(Dispatchers.Main) { vm.batchChapters(listOf(release), false) }.join()
            assertEquals(sameChapter.copy(completed = false), app.dao.progress(sameChapter.releaseId))
            assertNull(app.dao.progress(release.id))
        } finally {
            withContext(Dispatchers.Main) { vm.viewModelScope.cancel() }
            app.dao.resetProgress(id)
        }
    }

    @Test fun markAllReadUsesOnlyTheCachedFeedAndReportsOtherTitleFailures() = runBlocking<Unit> {
        val book = Manga(UUID.randomUUID().toString(), "Feed fixture", "", "")
        val noFeed = book.copy(id = UUID.randomUUID().toString())
        fun chapter(number: String, language: String): Chapter {
            val id = UUID.randomUUID().toString()
            return Chapter(id, book.id, JSONObject().put("id", id)
                .put("attributes", JSONObject().put("chapter", number).put("pages", 4).put("translatedLanguage", language))
                .put("relationships", JSONArray().put(JSONObject().put("type", "manga").put("id", book.id))).toString())
        }
        val retired = chapter("1", "en")
        val current = chapter("2", "en")
        val otherLanguage = chapter("3", "es")
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            throw java.io.IOException("Fixture is offline")
        }.build()
        val vm = withContext(Dispatchers.Main) {
            ReaderViewModel(app, null, SavedStateHandle(), Sources(client, client),
                discoverySettings = MutableStateFlow(Settings(enabledSources = "mangadex")), online = { false })
        }
        try {
            app.dao.putManga(book)
            app.dao.putTitlePreferences(TitlePreferences(book.id, language = "en"))
            app.dao.saveFeed(book.id, "en", listOf(retired))
            app.dao.saveFeed(book.id, "en", listOf(current))
            app.dao.saveFeed(book.id, "es", listOf(otherLanguage))
            withContext(Dispatchers.Main) { vm.batchTitles(listOf(noFeed, book), "Mark all read") }.join()
            assertEquals(2, requests.get())
            assertNull(app.dao.progress(retired.id))
            assertNull(app.dao.progress(otherLanguage.id))
            assertEquals(true, app.dao.progress(current.id)?.completed)
            assertEquals("Mark all read · 1 of 2 titles · 1 cached only · 1 failed", vm.notice.value)
        } finally {
            withContext(Dispatchers.Main) { vm.viewModelScope.cancel() }
            app.dao.resetProgress(book.id)
            for (table in listOf("shelf", "chapters", "chapter_index", "chapter_feeds", "chapter_preferences")) {
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM $table WHERE mangaId = ?", arrayOf(book.id))
            }
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM manga WHERE id = ?", arrayOf(book.id))
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun completeOfflineChapterRestoresWithoutResolvingUnknownRemoteCount() = runBlocking<Unit> {
        val token = UUID.randomUUID().toString()
        val book = Manga(sourceId("demonic", "/manga/$token"), "Offline restore fixture", "", "")
        val id = sourceId("demonic", "/reader/$token")
        val chapter = Chapter(id, book.id, JSONObject().put("id", id)
            .put("attributes", JSONObject().put("chapter", "1").put("pages", -1).put("translatedLanguage", "en"))
            .put("relationships", JSONArray().put(JSONObject().put("type", "manga").put("id", book.id))).toString())
        val directory = chapterDirectory(app, id)
        val requests = AtomicInteger()
        val source = Sources(OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            throw java.io.IOException("Fixture has no network")
        }.build())
        var vm: ReaderViewModel? = null
        try {
            app.dao.putManga(book)
            app.dao.putChapters(listOf(chapter))
            directory.mkdirs()
            val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
            try { repeat(2) { page -> pageFile(app, id, page).outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            } } } finally { bitmap.recycle() }
            app.dao.putDownload(Download(id, book.id, "Ch. 1", 2, 2, "Complete"))
            val state = NavigationState(tab = 0, title = book.id, reader = id, page = 1)
            val restoring = withContext(Dispatchers.Main) {
                ReaderViewModel(app, null, SavedStateHandle(mapOf("navigation" to state.encode())), source) { false }
            }
            vm = restoring
            withTimeout(5_000) { restoring.readerReady.first { it } }
            assertEquals(2, restoring.pageCount.value)
            assertEquals(1, restoring.readerPage.value)
            assertEquals(pageFile(app, id, 1), restoring.pageFileFor(checkNotNull(restoring.reader.value), 1))
            assertEquals(0, requests.get())
        } finally {
            withContext(Dispatchers.Main) { vm?.closeReader(); vm?.viewModelScope?.cancel() }
            app.dao.removeDownload(id)
            app.dao.resetProgress(book.id)
            directory.deleteRecursively()
            for (table in listOf("shelf", "chapters", "chapter_index")) {
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM $table WHERE mangaId = ?", arrayOf(book.id))
            }
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM manga WHERE id = ?", arrayOf(book.id))
        }
    }
}
