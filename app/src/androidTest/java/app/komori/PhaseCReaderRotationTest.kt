package app.komori

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import app.komori.data.*
import app.komori.ui.ReaderViewModel
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Phase C acceptance: real landscape configuration with a saved offline paged reader. */
class PhaseCReaderRotationTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun offlineRtlPageAndCompletionSurviveLandscapeRotation() = runBlocking<Unit> {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val token = UUID.randomUUID().toString()
        val titleId = sourceId("local", "/rotation/$token/")
        val id = sourceId("local", "/rotation/$token/chapter/")
        val release = Chapter(id, titleId, """{"id":"$id","attributes":{"chapter":"1","pages":5,"translatedLanguage":"en"},"relationships":[{"type":"manga","id":"$titleId"}]}""")
        val old = app.settings.flow.first()
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            app.settings.set("webtoon", false)
            app.settings.set("rtl", true)
            app.settings.set("detectWebtoon", false)
            app.settings.set("resume", true)
            app.settings.choice("orientation", "portrait")
            app.settings.number("preloadPages", 0)
            app.dao.putManga(Manga(titleId, "RTL rotation fixture", "", ""))
            app.dao.putTitlePreferences(TitlePreferences(titleId, readerMode = "rtl", language = "en"))
            app.dao.putChapters(listOf(release))
            app.dao.putDownload(Download(id, titleId, "Chapter 1", 5, 5, "Complete"))
            app.dao.putProgress(Progress(id, titleId, release.release().key, page = 1))
            val bitmap = Bitmap.createBitmap(200, 400, Bitmap.Config.RGB_565)
            try {
                chapterDirectory(app, id).mkdirs()
                for (page in 0..4) pageFile(app, id, page).outputStream().use { out ->
                    bitmap.eraseColor(if (page % 2 == 0) android.graphics.Color.GREEN else android.graphics.Color.BLUE)
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                }
            } finally { bitmap.recycle() }
            val activity = ActivityScenario.launch(MainActivity::class.java)
            scenario = activity
            lateinit var vm: ReaderViewModel
            activity.onActivity { owner ->
                vm = ViewModelProvider(owner)[ReaderViewModel::class.java]
            }
            fun awaitOrientation(orientation: Int) {
                val matched = AtomicBoolean()
                compose.waitUntil(10_000) {
                    activity.onActivity { matched.set(it.resources.configuration.orientation == orientation) }
                    matched.get()
                }
            }
            compose.waitUntil(10_000) { vm.settings.value.rtl && vm.settings.value.resume && vm.navigationRestored.value }
            val saved = app.dao.download(id)!!
            activity.onActivity { vm.readOffline(saved) }
            compose.waitUntil(10_000) { vm.readerReady.value && vm.readerFrame.value?.page == 1 }
            val session = vm.readerSession.value
            val viewport = compose.onNodeWithContentDescription("Reading area")
            viewport.assertIsDisplayed()
            awaitOrientation(Configuration.ORIENTATION_PORTRAIT)
            device.confirmFullscreenTutorial()
            compose.waitForIdle()
            val bounds = viewport.fetchSemanticsNode().boundsInWindow
            assertTrue(device.swipe(
                (bounds.left + bounds.width * .2f).toInt(), bounds.center.y.toInt(),
                (bounds.left + bounds.width * .8f).toInt(), bounds.center.y.toInt(), 40,
            ))
            compose.waitUntil(10_000) { vm.readerFrame.value?.page == 2 }
            assertFalse(app.dao.progress(id)!!.completed)

            app.settings.choice("orientation", "landscape")
            awaitOrientation(Configuration.ORIENTATION_LANDSCAPE)
            activity.onActivity { assertSame(vm, ViewModelProvider(it)[ReaderViewModel::class.java]) }
            viewport.assertIsDisplayed()
            assertEquals(session, vm.readerSession.value)
            assertEquals(id, vm.reader.value?.id)
            assertEquals(2, vm.readerPage.value)
            assertEquals(0f, vm.readerScroll.value, 0f)
            val checkpoint = app.dao.progress(id)!!
            assertEquals(2, checkpoint.page)
            assertEquals(0f, checkpoint.scroll, 0f)
            assertFalse(checkpoint.completed)
        } finally {
            scenario?.onActivity {
                ViewModelProvider(it)[ReaderViewModel::class.java].closeReader()
            }
            scenario?.close()
            app.settings.set("webtoon", old.webtoon)
            app.settings.set("rtl", old.rtl)
            app.settings.set("detectWebtoon", old.detectWebtoon)
            app.settings.set("resume", old.resume)
            app.settings.choice("orientation", old.orientation)
            app.settings.number("preloadPages", old.preloadPages)
            app.dao.removeDownload(id)
            chapterStorageRoot(app, id).deleteRecursively()
            for (table in listOf("progress", "shelf", "chapter_preferences", "chapter_index", "chapters", "manga")) {
                val column = if (table == "manga") "id" else "mangaId"
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM $table WHERE $column = ?", arrayOf(titleId))
            }
        }
    }
}
