package app.komori

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.core.app.ActivityScenario
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.komori.data.*
import app.komori.ui.ReaderViewModel
import app.komori.ui.WebtoonReader
import app.komori.domain.Release
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class ShortContinuousReaderTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun fourTinyChaptersLoadWhileTheFirstStillLeads() = tinyWindow(many = false)
    @Test fun manyTinyChaptersKeepTheWindowBoundedAcrossAGapAndRetry() = tinyWindow(many = true)
    @Test fun fullTinyWindowCanGoBackFromItsHead() = tinyWindow(many = true, middle = true)

    private fun tinyWindow(many: Boolean, middle: Boolean = false) = runBlocking<Unit> {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        val book = Manga(UUID.randomUUID().toString(), "Tiny continuous fixture", "", "")
        val chapters = (when {
            middle -> (1..9).toList()
            many -> listOf(1, 2, 4, 5, 6, 7, 8, 9, 10)
            else -> (1..4).toList()
        }).map {
            Release("${book.id}-$it", book.id, "$it", null, "", "en", emptyList(), "", 1)
        }
        val startIndex = if (middle) 1 else 0
        val gapAndRetry = many && !middle
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val failNext = java.util.concurrent.atomic.AtomicBoolean(gapAndRetry)
        val tiny = Bitmap.createBitmap(400, 16, Bitmap.Config.RGB_565).let { bitmap ->
            try { java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
            finally { bitmap.recycle() }
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = if (request.url.host == "tiny.invalid") tiny.toResponseBody() else {
                val id = request.url.pathSegments.last()
                check(chapters.any { it.id == id })
                requests.add(id)
                if (id == chapters[2].id && failNext.compareAndSet(true, false))
                    return@addInterceptor Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(404).message("Fixture unavailable").body("".toResponseBody()).build()
                """{"baseUrl":"https://tiny.invalid","chapter":{"hash":"$id","data":["1.png"],"dataSaver":["1.png"]}}""".toResponseBody()
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture").body(body).build()
        }.build()
        val old = app.settings.flow.first()
        val vm = withContext(Dispatchers.Main) { ReaderViewModel(app, Sources(client, client)) }
        val list = LazyListState(1)
        val activity = ActivityScenario.launch(MainActivity::class.java)
        fun await(stage: String, condition: () -> Boolean) {
            try { compose.waitUntil(10000, condition) }
            catch (e: ComposeTimeoutException) {
                throw AssertionError("$stage: requests=$requests, visible=${list.layoutInfo.visibleItemsInfo.map { it.key }}, " +
                    "continuous=${vm.settings.value.continuousChapters}, gapWarnings=${vm.settings.value.gapWarnings}", e)
            }
        }
        try {
            val preload = if (many) 10 else 0
            app.settings.number("preloadPages", preload)
            app.settings.set("continuousChapters", !gapAndRetry)
            app.settings.set("gapWarnings", true)
            withTimeout(5000) { vm.settings.first { it.continuousChapters == !gapAndRetry && it.preloadPages == preload && it.gapWarnings } }
            app.dao.putManga(book)
            withContext(Dispatchers.Main) {
                vm.selected.value = book
                vm.chapters.value = chapters
                vm.read(chapters[startIndex])
            }
            withTimeout(5000) { vm.readerReady.first { it } }
            val initialSession = vm.readerSession.value
            activity.onActivity { owner ->
                owner.setContent { MaterialTheme {
                    val session by vm.readerSession.collectAsStateWithLifecycle()
                    val start by vm.readerWindowStart.collectAsStateWithLifecycle()
                    Box(Modifier.width(300.dp).height(550.dp)) {
                        start?.takeIf { it.session == session }?.let {
                            key(session) { WebtoonReader(vm, it.chapter, state = list.takeIf { session == initialSession }) }
                        }
                    }
                } }
            }
            if (gapAndRetry) {
                await("Disabled footer") { compose.onAllNodesWithText("End of chapter").fetchSemanticsNodes().isNotEmpty() }
                assertEquals(listOf(chapters.first().id), requests.toList())
                app.settings.set("continuousChapters", true)
                await("Gap action") { compose.onAllNodesWithText("Continue across gap").fetchSemanticsNodes().isNotEmpty() }
                assertEquals(chapters.take(2).map { it.id }, requests.toList())
                compose.onNodeWithText("Continue across gap").performClick()
                await("Retry action") { compose.onAllNodesWithText("Retry next chapter").fetchSemanticsNodes().isNotEmpty() }
                assertEquals(chapters.take(3).map { it.id }, requests.toList())
                compose.onNodeWithText("Retry next chapter").performClick()
            }
            await("Fourth image") { list.layoutInfo.visibleItemsInfo.any { it.key == "${chapters[startIndex + 3].id}|0|0" } }
            assertEquals("The first image still leads the underfilled viewport", chapters[startIndex].id,
                list.layoutInfo.visibleItemsInfo.first { it.key.toString().count { c -> c == '|' } == 2 }
                    .key.toString().substringBefore('|'))
            val expected = chapters.drop(startIndex).take(4).map { it.id }.toMutableList()
            if (gapAndRetry) expected.add(2, chapters[2].id)
            assertEquals(expected, requests.toList())
            if (many) {
                val label = if (middle) "Go to previous chapter" else "Continue to next chapter"
                await("Full-window action") {
                    compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
                }
                compose.waitForIdle()
                assertEquals("A filled window must not request a fifth chapter automatically", expected, requests.toList())
                assertEquals(initialSession, vm.readerSession.value)
                compose.onNodeWithText(label).performClick()
                val destination = if (middle) chapters.first() else chapters[4]
                await("Explicit transition") { vm.readerSession.value == initialSession + 1 && vm.readerReady.value }
                assertEquals("Explicit navigation starts outside the correct edge of the full window",
                    destination.id, vm.reader.value?.id)
            }
        } finally {
            withContext(Dispatchers.Main) { vm.closeReader() }
            activity.close()
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            app.settings.number("preloadPages", old.preloadPages)
            app.settings.set("continuousChapters", old.continuousChapters)
            app.settings.set("gapWarnings", old.gapWarnings)
            java.io.File(app.cacheDir, "reader").listFiles().orEmpty().filter { it.name.startsWith(book.id) }.forEach { it.delete() }
            for (table in listOf("progress", "shelf", "manga")) {
                val column = if (table == "manga") "id" else "mangaId"
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM $table WHERE $column = ?", arrayOf(book.id))
            }
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

}

class ContinuousReaderTest {
    @Test
    fun scrollsAcrossFourOfflineChaptersWithoutButtonsAndKeepsProgress() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as KomoriApp
        val id = "continuous-test-${UUID.randomUUID()}"
        val old = app.settings.flow.first()
        var activity: MainActivity? = null
        try {
            app.settings.set("webtoon", true)
            app.settings.set("continuousChapters", true)
            app.settings.set("resume", false)
            app.dao.putManga(Manga(id, "Continuous reader test", "Synthetic test pages", ""))
            val chapters =
                (1..4).map { number ->
                    val chapterId = "$id-$number"
                    val json =
                        JSONObject()
                            .put("id", chapterId)
                            .put(
                                "attributes",
                                JSONObject()
                                    .put("chapter", "$number")
                                    .put("translatedLanguage", "en")
                                    .put("pages", 1),
                            )
                            .put(
                                "relationships",
                                JSONArray().put(JSONObject().put("type", "manga").put("id", id)),
                            )
                    val bitmap = Bitmap.createBitmap(500, 900, Bitmap.Config.RGB_565)
                    Canvas(bitmap).apply {
                        drawColor(
                            listOf(Color.BLUE, Color.GREEN, Color.YELLOW, Color.CYAN)[number - 1]
                        )
                        drawText(
                            "Chapter $number",
                            40f,
                            150f,
                            Paint().apply {
                                color = Color.BLACK
                                textSize = 50f
                            },
                        )
                    }
                    chapterDirectory(app, chapterId).mkdirs()
                    pageFile(app, chapterId, 0).outputStream().use {
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                    }
                    bitmap.recycle()
                    app.dao.putDownload(Download(chapterId, id, "Ch. $number", 1, 1, "Complete"))
                    Chapter(chapterId, id, json.toString())
                }
            app.dao.putChapters(chapters)
            activity =
                instrumentation.startActivitySync(
                    Intent(instrumentation.targetContext, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                ) as MainActivity
            lateinit var vm: ReaderViewModel
            instrumentation.runOnMainSync {
                vm = ViewModelProvider(activity!!)[ReaderViewModel::class.java]
            }
            val download = app.dao.download("$id-1")!!
            instrumentation.runOnMainSync { vm.readOffline(download) }
            waitUntil { vm.readerReady.value && vm.reader.value?.id == "$id-1" }
            val session = vm.readerSession.value
            val device = UiDevice.getInstance(instrumentation)
            device.confirmFullscreenTutorial()
            assertTrue("Reader must be in the foreground before injected gestures", device.wait(Until.hasObject(By.desc("Reading area")), 8000))
            assertFalse("Reader starts with controls hidden", device.hasObject(By.desc("Close reader")))
            SystemClock.sleep(1000)
            fun scroll(from: Float, to: Float) {
                val viewport = device.findObject(By.desc("Reading area"))?.visibleBounds
                    ?: throw AssertionError("Reader viewport missing before scroll")
                assertTrue("Reader swipe was not injected", device.swipe(viewport.centerX(),
                    viewport.top + (viewport.height() * from).toInt(), viewport.centerX(),
                    viewport.top + (viewport.height() * to).toInt(), 52))
            }
            repeat(18) {
                if (vm.reader.value?.id != "$id-4") {
                    scroll(.8f, .3f)
                    SystemClock.sleep(450)
                }
            }
            try { waitUntil { vm.reader.value?.id == "$id-4" } }
            catch (error: Throwable) {
                device.executeShellCommand("screencap -p /data/local/tmp/komori-continuous-failure.png")
                throw AssertionError("Forward continuity: reader=${vm.reader.value?.id} ready=${vm.readerReady.value} error=${vm.readerError.value}", error)
            }
            assertFalse("Scrolling must not reveal controls", device.hasObject(By.desc("Close reader")))
            assertEquals(
                "Continuous transitions must keep the same reader session",
                session,
                vm.readerSession.value,
            )
            waitUntil { runBlocking { app.dao.progress("$id-3")?.completed == true } }
            for (number in 1..3) assertTrue(
                "Chapter $number should be completed",
                app.dao.progress("$id-$number")!!.completed,
            )
            waitUntil { runBlocking { app.dao.shelf(id)?.lastRelease == "$id-4" } }
            assertEquals("$id-4", app.dao.shelf(id)?.lastRelease)
            repeat(30) {
                if (vm.reader.value?.id != "$id-1") {
                    scroll(.25f, .75f)
                    SystemClock.sleep(450)
                }
            }
            waitUntil { vm.reader.value?.id == "$id-1" }
            assertEquals("Backward loading retains the reader session", session, vm.readerSession.value)
            instrumentation.runOnMainSync {
                vm.read(chapters.first().release().copy(local = true))
                vm.scrollChapterPosition(chapters.last().release(), 0, 0f, session)
                assertEquals(
                    "Old scroll callbacks must not undo a manual chapter change",
                    "$id-1",
                    vm.reader.value?.id,
                )
            }
        } finally {
            activity?.let { owner ->
                val model = withContext(kotlinx.coroutines.Dispatchers.Main) { ViewModelProvider(owner)[ReaderViewModel::class.java] }
                instrumentation.runOnMainSync { model.closeReader(); model.viewModelScope.coroutineContext[kotlinx.coroutines.Job]?.cancel(); owner.finish() }
                model.viewModelScope.coroutineContext[kotlinx.coroutines.Job]?.join()
            }
            instrumentation.waitForIdleSync()
            app.settings.set("webtoon", old.webtoon)
            app.settings.set("continuousChapters", old.continuousChapters)
            app.settings.set("resume", old.resume)
            for (number in 1..4) chapterDirectory(app, "$id-$number").deleteRecursively()
            for (table in
                listOf(
                    "progress",
                    "downloads",
                    "chapters",
                    "shelf",
                    "chapter_preferences",
                    "chapter_feeds",
                    "chapter_index",
                )) app.database.openHelper.writableDatabase.execSQL(
                "DELETE FROM $table WHERE mangaId = ?",
                arrayOf(id),
            )
            app.database.openHelper.writableDatabase.execSQL(
                "DELETE FROM manga WHERE id = ?",
                arrayOf(id),
            )
        }
    }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15000
        while (!condition() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
        assertTrue("Timed out waiting for reader state", condition())
    }
}
