package app.komori

import android.graphics.drawable.Animatable
import android.widget.ImageView
import app.komori.data.*
import coil.imageLoader
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.ui.AnimatedReaderView
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AnimatedReaderGestureTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun pagedAnimationDecodeFailureOffersManualRetryWithoutAutomaticLoop() = kotlinx.coroutines.runBlocking<Unit> {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val application = instrument.targetContext.applicationContext as KomoriApp
        val previous = application.settings.flow.first()
        application.settings.set("webtoon", false)
        val id = "animation-failure-${UUID.randomUUID()}"
        val chapter = app.komori.domain.Release(id, "$id-title", "1", null, "", "en", emptyList(), "", 1, local = true)
        chapterDirectory(application, id).mkdirs()
        val file = pageFile(application, id, 0)
        instrument.context.assets.open("images/animated.gif").use { input -> file.outputStream().use { input.copyTo(it) } }
        application.dao.putDownload(Download(id, chapter.mangaId, chapter.label, 1, 1, "Complete"))
        val originalLoader = application.imageLoader
        val failingLoader = coil.ImageLoader.Builder(application).components {
            add(object : coil.intercept.Interceptor {
                override suspend fun intercept(chain: coil.intercept.Interceptor.Chain): coil.request.ImageResult =
                    coil.request.ErrorResult(null, chain.request, java.io.IOException("Fixture decoder failure"))
            })
        }.build()
        var vm: app.komori.ui.ReaderViewModel? = null
        try {
            coil.Coil.setImageLoader(failingLoader)
            compose.runOnUiThread {
                val model = app.komori.ui.ReaderViewModel(application) { _, _, _ -> app.komori.data.BrowsePage(emptyList(), false) }
                vm = model
            }
            withTimeout(5000) { requireNotNull(vm).settings.first { !it.webtoon } }
            compose.runOnUiThread {
                val model = requireNotNull(vm)
                model.read(chapter)
                compose.activity.setContent { MaterialTheme { app.komori.ui.ReaderScreen(model, chapter) } }
            }
            compose.waitUntil(5000) { vm?.readerError?.value?.contains("animation") == true }
            assertFalse(requireNotNull(vm).readerRetryAllowed.value)
            assertFalse(requireNotNull(vm).readerSourceAction.value)
            assertEquals(0L, requireNotNull(vm).readerRetryAt.value)
            compose.onNodeWithText("Retry").assertExists()
            compose.onAllNodesWithText("Retrying this page", substring = true).assertCountEquals(0)
            assertFalse("A final page file and valid image header are not completion",
                checkNotNull(application.dao.progress(id)).completed)
            val model = requireNotNull(vm)
            withContext(kotlinx.coroutines.Dispatchers.Main) { model.finishChapter() }.join()
            assertFalse("Advancing after a failed final decode must not complete the chapter",
                checkNotNull(application.dao.progress(id)).completed)
            assertTrue(app.komori.data.DownloadMaintenance(application).previewRead().chapters.none { it.releaseId == id })
            compose.runOnUiThread { model.read(chapter) }
            compose.waitUntil(5000) { model.readerError.value?.contains("animation") == true }
            compose.onNodeWithText("Skip without marking read").performClick()
            compose.waitUntil(5000) { model.reader.value == null }
            assertFalse(requireNotNull(application.dao.progress(id)).completed)
            compose.runOnUiThread { model.read(chapter) }
            compose.waitUntil(5000) { model.readerError.value?.contains("animation") == true }
            compose.runOnUiThread {
                val activity = compose.activity
                activity.volumeNavigation = model::navigateReader
                try {
                    assertTrue(activity.window.callback.dispatchKeyEvent(android.view.KeyEvent(
                        android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_DOWN,
                    )))
                } finally { activity.volumeNavigation = null }
            }
            compose.waitUntil(5000) { model.reader.value == null }
            assertFalse(requireNotNull(application.dao.progress(id)).completed)
            assertTrue(DownloadMaintenance(application).previewRead().chapters.none { it.releaseId == id })
            val next = chapter.copy(id = "$id-next", number = "2", pages = 2)
            compose.runOnUiThread {
                model.chapters.value = listOf(chapter, next)
                model.read(chapter)
                compose.activity.setContent {
                    val current by model.reader.collectAsState()
                    MaterialTheme { current?.let { app.komori.ui.ReaderScreen(model, it) } }
                }
            }
            compose.waitUntil(5000) { model.readerError.value?.contains("animation") == true }
            val show = compose.onNodeWithContentDescription("Reading area").fetchSemanticsNode()
                .config[SemanticsActions.CustomActions].single { it.label == "Show reader controls" }
            compose.runOnIdle { assertTrue(show.action()) }
            compose.onNodeWithText("Next chapter").performClick()
            compose.waitUntil(5000) { model.reader.value?.id == next.id && model.readerReady.value }
            assertFalse(requireNotNull(application.dao.progress(id)).completed)
            assertTrue(DownloadMaintenance(application).previewRead().chapters.none { it.releaseId == id })
            withContext(kotlinx.coroutines.Dispatchers.Main) { model.batchChapters(listOf(chapter), true) }.join()
            assertTrue(DownloadMaintenance(application).previewRead().chapters.any { it.releaseId == id })
            withContext(kotlinx.coroutines.Dispatchers.Main) { model.batchChapters(listOf(chapter), false) }.join()
            compose.runOnUiThread { model.read(chapter) }
            compose.waitUntil(5000) { model.readerError.value?.contains("animation") == true }
            val completed = async(kotlinx.coroutines.Dispatchers.IO) {
                application.dao.observeProgressForManga(chapter.mangaId).first { rows ->
                    rows.any { it.releaseId == id && it.completed }
                }
            }
            try {
                coil.Coil.setImageLoader(originalLoader)
                compose.onNodeWithText("Retry").performClick()
                compose.waitUntil(5000) { completed.isCompleted }
                completed.await()
                assertTrue(DownloadMaintenance(application).previewRead().chapters.any { it.releaseId == id })
            } finally { completed.cancel() }
        } finally {
            compose.runOnUiThread {
                compose.activity.setContent {}
                vm?.closeReader()
                vm?.viewModelScope?.cancel()
            }
            vm?.viewModelScope?.coroutineContext?.get(kotlinx.coroutines.Job)?.join()
            compose.waitForIdle()
            coil.Coil.setImageLoader(originalLoader); failingLoader.shutdown()
            application.settings.set("webtoon", previous.webtoon)
            chapterDirectory(application, id).deleteRecursively()
            application.dao.removeDownload(id)
            val database = application.database.openHelper.writableDatabase
            for (table in listOf("progress", "shelf"))
                database.execSQL("DELETE FROM $table WHERE mangaId = ?", arrayOf(chapter.mangaId))
        }
    }

    @Test fun tiledPageTapFiresOnceAndDoubleTapDoesNotOpenControls() {
        val taps = AtomicInteger()
        val bitmap = android.graphics.Bitmap.createBitmap(400, 800, android.graphics.Bitmap.Config.RGB_565)
        var view: app.komori.ui.ReaderImageView? = null
        try {
            compose.runOnUiThread { compose.activity.setContent { MaterialTheme {
                AndroidView(factory = { context -> app.komori.ui.ReaderImageView(context).also {
                    view = it
                    it.onReaderTap = { _, _ -> taps.incrementAndGet() }
                    it.setMaxScale(5f)
                    it.setImage(com.davemorrissey.labs.subscaleview.ImageSource.bitmap(bitmap))
                } }, modifier = Modifier.fillMaxSize().testTag("tiled-reader"), onReset = null, onRelease = { it.recycle() })
            } } }
            compose.waitUntil(5000) {
                var ready = false
                compose.runOnUiThread { ready = view?.isReady == true }
                ready
            }
            val image = compose.onNodeWithTag("tiled-reader")
            image.performTouchInput { click(center) }
            compose.waitUntil(3000) { taps.get() > 0 }
            compose.runOnIdle { assertEquals(1, taps.get()) }
            image.performTouchInput { doubleClick(center) }
            compose.runOnIdle { assertEquals("Zoom must not open controls", 1, taps.get()) }
        } finally {
            compose.runOnUiThread { compose.activity.setContent {} }
            compose.waitForIdle()
            // The view owns this bitmap and recycles it from onRelease after detachment.
        }
    }

    @Test fun offlineAnimationRunsAndPreservesTapSwipeZoomAndAccessibleClick() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val file = File.createTempFile("reader-animation-", ".img", instrument.targetContext.cacheDir)
        instrument.context.assets.open("images/animated.gif").use { input -> file.outputStream().use { input.copyTo(it) } }
        val turns = AtomicInteger(); val taps = AtomicInteger()
        var view: AnimatedReaderView? = null
        try {
            compose.runOnUiThread { compose.activity.setContent { MaterialTheme {
                AndroidView(factory = { context -> AnimatedReaderView(context).also {
                    view = it
                    it.onReaderSwipe = { turns.incrementAndGet() }
                    it.onReaderTap = { _, _ -> taps.incrementAndGet() }
                    it.load(file) { fail("Fixture GIF must decode") }
                } }, modifier = Modifier.fillMaxSize().testTag("animated-reader"), onReset = null, onRelease = { it.release() })
            } } }
            compose.waitUntil(5000) {
                var running = false
                compose.runOnUiThread { running = (((view?.getChildAt(0) as? ImageView)?.drawable) as? Animatable)?.isRunning == true }
                running
            }
            val image = compose.onNodeWithTag("animated-reader")
            image.performTouchInput { swipeLeft() }
            assertEquals(1, turns.get()); assertEquals(0, taps.get())
            image.performTouchInput { click(center) }
            compose.waitUntil(3000) { taps.get() == 1 }
            image.performTouchInput { doubleClick(center) }
            image.performTouchInput { swipeLeft() }
            assertEquals("A zoomed pan must not turn the page", 1, turns.get())
            assertEquals("Double tap must not open controls", 1, taps.get())
            compose.runOnUiThread { assertTrue(requireNotNull(view).performClick()) }
            assertEquals(2, taps.get())
        } finally {
            compose.runOnUiThread { compose.activity.setContent {} }
            compose.waitForIdle()
            file.delete()
        }
    }
}
