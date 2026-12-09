package app.komori

import android.os.Bundle
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.komori.data.*
import app.komori.ui.ReaderViewModel
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Driven by scripts/upgrade_preservation.py, not connectedAndroidTest. */
class UpgradePreservationTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
    private val args get() = InstrumentationRegistry.getArguments()
    private val manga = Manga(BOOK, "Preservation fixture", "Synthetic offline title", "", status = "ongoing")
    private val linkedManga = Manga(LINKED, "Linked source title", "", "")
    private val shelf = Shelf(BOOK, saved = true, liked = true, status = "Reading", lastRelease = CHAPTER, touched = 1720000000000L)
    private val progress = Progress(CHAPTER, BOOK, "$BOOK|en|2|7", page = 1, scroll = 0.375f)
    private val preferences = TitlePreferences(BOOK, GROUP, strict = true, readerMode = "rtl", language = "en")
    private val link = MigrationLink(BOOK, LINKED, 1720000000123L)
    private val membership = CategoryMembership(BOOK, CATEGORY)
    private val chapter = Chapter(CHAPTER, BOOK, JSONObject()
        .put("id", CHAPTER)
        .put("attributes", JSONObject().put("chapter", "7").put("volume", "2").put("pages", 2).put("translatedLanguage", "en"))
        .put("relationships", JSONArray().put(JSONObject().put("type", "manga").put("id", BOOK))
            .put(JSONObject().put("type", "scanlation_group").put("id", GROUP)))
        .toString())
    private val download = Download(CHAPTER, BOOK, "Vol. 2 · Ch. 7", 2, 2, "Complete", queuePosition = 73)
    private val category get() = LibraryCategory(CATEGORY, "Upgrade ${args.getString("upgradeFixtureToken")}", 11)
    private val search = SavedSearch(SEARCH, "Upgrade search", NavigationState(tab = 1, source = "mangadex", query = "fixture"))
    private val pagePaths = listOf("/data-saver/upgrade825/1.png", "/data-saver/upgrade825/2.png")
    // Two different, valid 8x12 RGB PNGs, never fetched from a real source.
    private val pages = listOf(
        "iVBORw0KGgoAAAANSUhEUgAAAAgAAAAMCAIAAADQ/GvKAAAAEklEQVR4nGOQi7LBihhGJdARAIU1Q4GWkBX+AAAAAElFTkSuQmCC",
        "iVBORw0KGgoAAAANSUhEUgAAAAgAAAAMCAIAAADQ/GvKAAAAEklEQVR4nGNwE6nAihhGJdARABWeTsEvxVTwAAAAAElFTkSuQmCC",
    ).map { Base64.getDecoder().decode(it) }

    @Test fun seedOldInstall() = runBlocking {
        assumeTrue(args.getString("upgradePreservationPhase") == "seed")
        withTimeout(30_000) {
            checkInstall(expectedCode = 150, expectedName = "0.8.25")
            assertFalse("Seed only runs on the fresh baseline install", app.legacySourceInstall)
            app.startupRecovery?.join()
            assertEquals(emptyList<String>(), app.dao.allMangaIds())
            assertFalse(chapterDirectory(app, CHAPTER).exists())

            app.dao.putManga(manga)
            app.dao.putManga(linkedManga)
            app.dao.putChapters(listOf(chapter))
            app.dao.putShelf(shelf)
            app.dao.putProgress(progress)
            app.dao.putTitlePreferences(preferences)
            app.dao.putCategory(category)
            app.dao.putMembership(membership)
            app.dao.putLink(link)

            app.settings.language("ja")
            app.settings.choice("theme", "light")
            app.settings.number("brightness", 37)
            app.settings.set("autoUpdateDownload", false)
            app.settings.set("continuousChapters", false)
            app.settings.libraryView("library:$CATEGORY", default = true)
            app.settings.libraryView("collection:Downloaded")
            app.settings.saveSearch(search)
            app.settings.enableSource("hive", false)
            app.settings.enableSource("mangadex", true)
            app.settings.sources("mangadex,weeb,asura,demonic,atsu")

            // Drive the actual 0.8.25 worker's storage path, replacing only its HTTP transport.
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val path = chain.request().url.encodedPath
                val body = when (path) {
                    "/at-home/server/$CHAPTER" ->
                        """{"baseUrl":"https://upgrade.invalid","chapter":{"hash":"upgrade825","dataSaver":["1.png","2.png"]}}""".toResponseBody()
                    in pagePaths -> pages[pagePaths.indexOf(path)].toResponseBody()
                    else -> throw IOException("Unexpected fixture request: $path")
                }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(body).build()
            }.build()
            try {
                app.dao.putDownload(download.copy(done = 0, state = "Queued"))
                val worker = TestListenableWorkerBuilder<ChapterDownloadWorker>(app)
                    .setInputData(workDataOf("chapter" to CHAPTER)).build()
                assertEquals(ListenableWorker.Result.success(), worker.download(Sources(client, client)))
            } finally {
                client.dispatcher.executorService.shutdown()
            }
            assertPersisted()
            reportCompleted("seed")
        }
    }

    @Test fun verifyUpdatedInstall() = runBlocking {
        assumeTrue(args.getString("upgradePreservationPhase") == "verify")
        withTimeout(30_000) {
            checkInstall(expectedCode = 151)
            assertTrue("Candidate must see the pre-existing app data at startup", app.legacySourceInstall)
            app.startupRecovery?.join()
            assertPersisted()
            val offline = OkHttpClient.Builder().addInterceptor {
                throw AssertionError("An intact downloaded page must not use HTTP: ${it.request().url}")
            }.build()
            val vm = withContext(Dispatchers.Main) { ReaderViewModel(app, Sources(offline, offline), online = { false }) }
            try {
                for (index in pages.indices) {
                    assertEquals(pageFile(app, CHAPTER, index), vm.pageFileFor(chapter.release(), index, dataSaver = true))
                }
            } finally {
                withContext(Dispatchers.Main) { vm.viewModelScope.cancel() }
                offline.dispatcher.executorService.shutdown()
            }
            reportCompleted("verify")
        }
    }

    private fun reportCompleted(phase: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
            putString("upgradePreservationCompleted", phase)
        })
    }

    @Suppress("DEPRECATION")
    private fun checkInstall(expectedCode: Int, expectedName: String? = null) {
        assertEquals("app.komori.reader.debug", app.packageName)
        val installed = app.packageManager.getPackageInfo(app.packageName, 0)
        assertEquals(expectedCode, installed.versionCode)
        if (expectedName != null) assertEquals(expectedName, installed.versionName)
        assertTrue("Fixture token required", args.getString("upgradeFixtureToken").orEmpty().matches(Regex("[a-f0-9]{32}")))
    }

    private suspend fun assertPersisted() {
        assertEquals(setOf(BOOK, LINKED), app.dao.allMangaIds().toSet())
        assertEquals(manga, app.dao.manga(BOOK))
        assertEquals(linkedManga, app.dao.manga(LINKED))
        assertEquals(LINKED, sourceId("asura", "/manga/upgrade-preservation"))
        assertEquals(shelf, app.dao.shelf(BOOK))
        assertEquals(chapter, app.dao.chapter(CHAPTER))
        assertEquals(progress.chapterKey, app.dao.chapter(CHAPTER)?.release()?.key)
        assertEquals(progress, app.dao.progress(CHAPTER))
        assertEquals(preferences, app.dao.titlePreferences(BOOK))
        assertEquals(listOf(category), app.dao.backupCategories())
        assertEquals(listOf(membership), app.dao.backupMemberships())
        assertEquals(listOf(link), app.dao.backupLinks())
        assertEquals(listOf(download), app.dao.observeDownloads().first())

        val settings = app.settings.flow.first()
        assertEquals("ja", settings.language)
        assertEquals("light", settings.theme)
        assertEquals(37, settings.brightness)
        assertFalse(settings.autoUpdateDownload)
        assertFalse(settings.continuousChapters)
        assertEquals("library:$CATEGORY", settings.libraryStart)
        assertEquals("collection:Downloaded", settings.lastLibraryView)
        assertEquals(listOf(search), savedSearches(settings.savedSearches))
        assertEquals("mangadex,weeb,asura,demonic,atsu", settings.sources)
        assertEquals(setOf("mangadex", "weeb", "asura", "demonic", "atsu"), settings.enabledSources.split(',').toSet())
        assertFalse(settings.adultSourcesConfirmed)

        assertEquals(pagePaths.joinToString("\n"), File(chapterDirectory(app, CHAPTER), "manifest").readText())
        for ((index, expected) in pages.withIndex()) {
            val file = pageFile(app, CHAPTER, index)
            assertTrue("Missing or invalid downloaded page $index", validImage(file))
            assertArrayEquals("Downloaded bytes/order changed for page $index", expected, file.readBytes())
            assertEquals(MessageDigest.getInstance("SHA-256").digest(expected).joinToString("") { "%02x".format(it) },
                File(file.parentFile, "${file.name}.sha256").readText())
            assertFalse(repairMarker(app, CHAPTER, index).exists())
        }
    }

    private companion object {
        const val BOOK = "82500000-0000-4000-8000-000000000001"
        const val CHAPTER = "82500000-0000-4000-8000-000000000002"
        const val CATEGORY = "82500000-0000-4000-8000-000000000003"
        const val GROUP = "82500000-0000-4000-8000-000000000004"
        const val SEARCH = "82500000-0000-4000-8000-000000000005"
        const val LINKED = "asura:L21hbmdhL3VwZ3JhZGUtcHJlc2VydmF0aW9u"
    }
}
