package app.komori

import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.komori.data.*
import app.komori.domain.Release
import app.komori.ui.ReaderViewModel
import app.komori.ui.UpdateViewModel
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule

class NavigationHistoryTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun backCancelsStartReadingBeforeProgressReturns() = supersedeStartReading(replaceTitle = false)

    @Test fun newerTitleCancelsStartReadingBeforeProgressReturns() = supersedeStartReading(replaceTitle = true)

    private fun supersedeStartReading(replaceTitle: Boolean) = runBlocking<Unit> {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        val queries = Executors.newSingleThreadExecutor()
        val db = Room.inMemoryDatabaseBuilder(app, LibraryDatabase::class.java).setQueryExecutor(queries).build()
        val id = sourceId("local", "/route-${UUID.randomUUID()}")
        val title = Manga(id, "Route fixture", "", "")
        val replacement = Manga(sourceId("local", "/new-route-${UUID.randomUUID()}"), "New title", "", "")
        val chapter = Release("$id-chapter", id, "1", null, "", "en", emptyList(), "", 1, local = true)
        val client = OkHttpClient.Builder().addInterceptor { error("Local route must not fetch") }.build()
        val model = withContext(Dispatchers.Main) {
            ReaderViewModel(app, null, SavedStateHandle(), Sources(client, client), database = db)
        }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            db.dao().putManga(title)
            db.dao().putManga(replacement)
            withContext(Dispatchers.Main) {
                model.open(title)
            }.join()
            queries.execute { entered.countDown(); check(release.await(10, TimeUnit.SECONDS)) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val start = withContext(Dispatchers.Main) {
                model.chapters.value = listOf(chapter)
                model.startReading().also {
                    assertFalse("Progress query must still be pending", it.isCompleted)
                    if (replaceTitle) model.open(replacement) else model.back()
                }
            }
            release.countDown()
            withTimeout(5000) { start.join() }
            assertEquals(replacement.id.takeIf { replaceTitle }, model.selected.value?.id)
            assertNull("Superseded Start reading must not reopen the reader", model.reader.value)
        } finally {
            release.countDown()
            withContext(Dispatchers.Main) { model.closeReader() }
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
            queries.shutdownNow()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun returningFromCreatorRestartsOnlyTheInterruptedFeed() = runBlocking<Unit> {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        val title = Manga("history-${UUID.randomUUID()}", "Interrupted details", "", "")
        val db = Room.inMemoryDatabaseBuilder(app, LibraryDatabase::class.java).build()
        val paused = CountDownLatch(1)
        val release = CountDownLatch(1)
        val feeds = java.util.concurrent.atomic.AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/manga/${title.id}/feed" -> {
                    if (feeds.incrementAndGet() == 1) {
                        paused.countDown()
                        check(release.await(10, TimeUnit.SECONDS))
                    }
                    """{"data":[{"id":"history-release","attributes":{"pages":2,"chapter":"1","translatedLanguage":"en"},"relationships":[{"type":"manga","id":"${title.id}"}]}],"offset":0,"total":1}"""
                }
                "/manga/${title.id}" -> """{"data":{"id":"${title.id}","attributes":{"title":{"en":"Interrupted details"}},"relationships":[]}}"""
                "/manga" -> """{"data":[],"offset":0,"total":0}"""
                "/manga/tag" -> """{"data":[]}"""
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture").body(body.toResponseBody()).build()
        }.build()
        val model = withContext(Dispatchers.Main) {
            ReaderViewModel(app, null, SavedStateHandle(), Sources(client, client),
                discoverySettings = MutableStateFlow(Settings(enabledSources = "mangadex")), database = db, online = { true })
        }
        try {
            val first = withContext(Dispatchers.Main) { model.open(title) }
            assertTrue(paused.await(5, TimeUnit.SECONDS))
            val entry = model.navigationEntry.value
            withContext(Dispatchers.Main) {
                model.browseCreator(Creator("history-author", "Fixture creator", "author"))
                assertNull(model.selected.value)
                model.back()
            }
            release.countDown()
            compose.waitUntil(10000) { !model.loading.value && (model.chapters.value.isNotEmpty() || model.error.value != null) }
            assertNull("Restored feed failed", model.error.value)
            assertTrue(first.isCancelled)
            assertEquals(entry, model.navigationEntry.value)
            assertEquals(title.id, model.selected.value?.id)
            assertEquals(listOf("history-release"), model.chapters.value.map { it.id })
            assertEquals(2, feeds.get())
            withContext(Dispatchers.Main) { model.back() }
            assertNull(model.selected.value)
        } finally {
            release.countDown()
            withContext(Dispatchers.Main) { model.closeReader() }
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun explicitChapterWinsOverBlockedOfflineContinue() = gatedLookup("SELECT * FROM progress WHERE mangaId") { db, model, title, rows, entered, release ->
        val downloads = rows.map { Download(it.id, title.id, it.release().label, 1, 1, "Complete") }
        downloads.forEach { db.dao().putDownload(it) }
        val older = withContext(Dispatchers.Main) { model.readOffline(downloads[0], chooseStart = true) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        withContext(Dispatchers.Main) { model.read(rows[1].release()) }
        release.countDown()
        withTimeout(5000) { older.join() }
        assertEquals(rows[1].id, model.reader.value?.id)
    }

    @Test fun dismissingUpdatesCancelsItsPendingChapterLookup() = gatedLookup("SELECT * FROM chapters WHERE id") { _, model, title, rows, entered, release ->
        val older = withContext(Dispatchers.Main) {
            model.updatesVisible.value = true
            model.openLibraryUpdate(LibraryUpdate(title.id, rows[0].id, "Chapter 1", 0))
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        withContext(Dispatchers.Main) { model.closeLibraryUpdates() }
        release.countDown()
        withTimeout(5000) { older.join() }
        assertNull(model.selected.value)
        assertNull(model.reader.value)
        assertFalse(model.updatesVisible.value)
    }

    private fun gatedLookup(
        statement: String,
        exercise: suspend (LibraryDatabase, ReaderViewModel, Manga, List<Chapter>, CountDownLatch, CountDownLatch) -> Unit,
    ) = runBlocking<Unit> {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        val title = Manga(sourceId("local", "/lookup-${UUID.randomUUID()}"), "Lookup fixture", "", "")
        val rows = (1..2).map { page ->
            val id = "${title.id}-$page"
            Chapter(id, title.id, """{"id":"$id","attributes":{"chapter":"$page","pages":1,"translatedLanguage":"en"},"relationships":[{"type":"manga","id":"${title.id}"}]}""")
        }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val armed = java.util.concurrent.atomic.AtomicBoolean()
        @Suppress("DEPRECATION")
        val db = Room.inMemoryDatabaseBuilder(app, LibraryDatabase::class.java)
            .setQueryCallback({ sql, _ ->
                if (sql.startsWith(statement) && armed.compareAndSet(true, false)) {
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                }
            }, Executor { it.run() }).build()
        val client = OkHttpClient.Builder().addInterceptor { error("Local route must not fetch") }.build()
        val model = withContext(Dispatchers.Main) {
            ReaderViewModel(app, null, SavedStateHandle(), Sources(client, client), database = db)
        }
        try {
            db.dao().putManga(title)
            db.dao().putChapters(rows)
            armed.set(true)
            exercise(db, model, title, rows, entered, release)
        } finally {
            release.countDown()
            withContext(Dispatchers.Main) { model.closeReader() }
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    private fun waitForNative(device: UiDevice, condition: androidx.test.uiautomator.SearchCondition<Boolean>, timeout: Long): Boolean =
        device.wait(object : androidx.test.uiautomator.Condition<UiDevice, Boolean> {
            override fun apply(device: UiDevice): Boolean {
                compose.waitForIdle()
                if (android.os.Build.VERSION.SDK_INT >= 34)
                    InstrumentationRegistry.getInstrumentation().uiAutomation.clearCache()
                return condition.apply(device)
            }
        }, timeout)
    @Test
    fun leavingReaderRestoresChapterListPixelOffset() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as KomoriApp
        val device = UiDevice.getInstance(instrumentation)
        val id = "scroll-test-${java.util.UUID.randomUUID()}"
        val releases =
            (1..30).map {
                Release("$id-$it", id, "$it", null, "", "en", emptyList(), "Test", 1, local = true)
            }
        val bitmap =
            android.graphics.Bitmap.createBitmap(100, 100, android.graphics.Bitmap.Config.RGB_565)
        bitmap.eraseColor(android.graphics.Color.GREEN)
        for (release in releases) {
            chapterDirectory(app, release.id).mkdirs()
            pageFile(app, release.id, 0).outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        bitmap.recycle()
        val activity =
            instrumentation.startActivitySync(
                Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ) as MainActivity
        lateinit var vm: ReaderViewModel
        instrumentation.runOnMainSync {
            vm = ViewModelProvider(activity)[ReaderViewModel::class.java]
            ViewModelProvider(activity)[UpdateViewModel::class.java].dismiss()
            vm.selected.value = Manga(id, "Scroll restoration", "Offline fixture", "")
            vm.chapters.value = releases
        }
        try {
            assertTrue(waitForNative(device, Until.hasObject(By.text("Title details")), 8000))
            compose.waitForIdle()
            repeat(3) {
                device.swipe(
                    device.displayWidth / 2,
                    device.displayHeight * 4 / 5,
                    device.displayWidth / 2,
                    device.displayHeight / 3,
                    30,
                )
            }
            compose.waitForIdle()
            device.waitForIdle()
            val (label, bounds) = device.findObjects(By.textStartsWith("Ch. ")).firstNotNullOf { row ->
                try {
                    val bounds = row.visibleBounds
                    row.text?.takeIf { bounds.height() > 20 }?.let { it to bounds }
                } catch (_: androidx.test.uiautomator.StaleObjectException) { null }
            }
            device.click(bounds.centerX(), bounds.centerY())
            compose.waitForIdle()
            val deadline = android.os.SystemClock.uptimeMillis() + 8000
            while (
                !vm.readerReady.value && android.os.SystemClock.uptimeMillis() < deadline
            ) android.os.SystemClock.sleep(50)
            assertTrue("Reader start: tapped=$label reader=${vm.reader.value?.id} error=${vm.readerError.value}", vm.readerReady.value)
            instrumentation.runOnMainSync { vm.closeReader() }
            assertTrue(waitForNative(device, Until.hasObject(By.text(label)), 5000))
            compose.waitForIdle()
            device.waitForIdle()
            assertEquals(bounds, device.findObject(By.text(label)).visibleBounds)
        } catch (error: Throwable) {
            runCatching { device.takeScreenshot(java.io.File(app.getExternalFilesDir(null), "reader-entry-failure.png")) }
            runCatching { device.dumpWindowHierarchy(java.io.File(app.getExternalFilesDir(null), "reader-entry-failure.xml")) }
            throw error
        } finally {
            instrumentation.runOnMainSync { vm.closeReader(); vm.viewModelScope.coroutineContext[kotlinx.coroutines.Job]?.cancel(); activity.finish() }
            kotlinx.coroutines.runBlocking { vm.viewModelScope.coroutineContext[kotlinx.coroutines.Job]?.join() }
            instrumentation.waitForIdleSync()
            releases.forEach { chapterDirectory(app, it.id).deleteRecursively() }
            kotlinx.coroutines.runBlocking {
                app.dao.resetProgress(id)
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM shelf WHERE mangaId = ?", arrayOf(id))
            }
        }
    }

    @Test
    fun backRestoresExactGridOffsetAndSearchFilterHistory() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val activity =
            instrumentation.startActivitySync(
                Intent(instrumentation.targetContext, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ) as MainActivity
        lateinit var vm: ReaderViewModel
        instrumentation.runOnMainSync {
            vm = ViewModelProvider(activity)[ReaderViewModel::class.java]
            ViewModelProvider(activity)[UpdateViewModel::class.java].dismiss()
            vm.currentTab.value = 1
            vm.activeSource.value = "demonic"
            vm.results.value =
                (1..80).map { Manga("demonic:history-$it", "History title $it", "Fixture", "") }
        }
        try {
            assertTrue(waitForNative(device, Until.hasObject(By.desc("History title 1")), 8000))
            device.swipe(
                device.displayWidth / 2,
                device.displayHeight * 3 / 4,
                device.displayWidth / 2,
                device.displayHeight / 3,
                30,
            )
            compose.waitForIdle()
            device.waitForIdle()
            val cover =
                device.findObjects(By.descStartsWith("History title ")).first {
                    val visible = it.visibleBounds
                    visible.height() > 200 && visible.centerY() in (device.displayHeight / 3)..(device.displayHeight * 4 / 5)
                }
            val description = cover.contentDescription
            val bounds = cover.visibleBounds
            cover.click()
            assertTrue(waitForNative(device, Until.hasObject(By.text("Title details")), 5000))
            device.findObject(By.desc("Back")).click()
            assertTrue(waitForNative(device, Until.hasObject(By.desc(description)), 5000))
            assertEquals(
                "Returning from a title must retain the exact pixel offset",
                bounds,
                device.findObject(By.desc(description)).visibleBounds,
            )

            // Search history restores full result snapshots, query, source, filters and page entry.
            instrumentation.runOnMainSync {
                vm.submitSearch("forest")
                vm.applyFilter(BrowseFilter(tags = setOf("action")))
                vm.submitSearch("city")
                assertTrue(vm.browseFilter.value.tags.isEmpty())
                vm.back()
                assertEquals("forest", vm.searchQuery.value)
                assertEquals(setOf("action"), vm.browseFilter.value.tags)
                vm.back()
                assertEquals("forest", vm.searchQuery.value)
                assertTrue(vm.browseFilter.value.tags.isEmpty())
                vm.back()
                assertEquals("", vm.searchQuery.value)
            }
            assertTrue(waitForNative(device, Until.hasObject(By.desc(description)), 5000))
            assertEquals(bounds, device.findObject(By.desc(description)).visibleBounds)
            device.findObject(By.desc(description)).click()
            assertTrue(waitForNative(device, Until.hasObject(By.text("Title details")), 5000))
            val title = vm.selected.value!!
            instrumentation.runOnMainSync { vm.browseTag(title, SourceTag("action", "Action")) }
            assertTrue(waitForNative(device, Until.hasObject(By.desc("Open search")), 5000))
            device.pressBack()
            assertTrue(waitForNative(device, Until.hasObject(By.text("Title details")), 5000))
            assertEquals(title.id, vm.selected.value?.id)
            device.findObject(By.desc("Back")).click()
            assertTrue(waitForNative(device, Until.hasObject(By.desc(description)), 5000))
            assertEquals(bounds, device.findObject(By.desc(description)).visibleBounds)
        } catch (error: Throwable) {
            device.executeShellCommand("screencap -p /data/local/tmp/komori-navigation-failure.png")
            throw error
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
