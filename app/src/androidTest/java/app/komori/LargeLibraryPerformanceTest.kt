package app.komori

import android.content.Intent
import android.os.Debug
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import androidx.compose.runtime.Recomposer
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import app.komori.data.*
import app.komori.ui.*
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class LargeLibraryPerformanceTest {
    @OptIn(androidx.compose.runtime.ExperimentalComposeApi::class)
    @Test fun thousandTitleLibraryAndFiftyThousandIndexedProgressRowsStayLazyAndScoped() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as KomoriApp
        val device = UiDevice.getInstance(instrumentation)
        val prefix = "perf-${UUID.randomUUID()}"
        val settings = app.settings.flow.first()
        var activity: MainActivity? = null
        var vm: ReaderViewModel? = null
        val before = Debug.getPss()
        val seedStart = System.nanoTime()
        try {
            app.settings.set("showContinue", false)
            app.settings.set("libraryAlphabetical", false)
            app.settings.libraryView("collection:Saved", true)
            app.settings.libraryView("collection:Saved")
            app.database.withTransaction {
                val sql = app.database.openHelper.writableDatabase
                val progress = sql.compileStatement("INSERT INTO progress(releaseId,mangaId,chapterKey,page,completed,scroll) VALUES(?,?,?,?,?,?)")
                val index = sql.compileStatement("INSERT INTO chapter_index(releaseId,mangaId,chapterKey,language,active) VALUES(?,?,?,'en',1)")
                val chapters = sql.compileStatement("INSERT INTO chapters(id,mangaId,json) VALUES(?,?,?)")
                try {
                    repeat(1000) { book ->
                        val id = "$prefix-$book"
                        app.dao.putManga(Manga(id, "Perf library $book", "Synthetic performance fixture", ""))
                        app.dao.putShelf(Shelf(id, saved = true, touched = System.currentTimeMillis() + book))
                        repeat(50) { chapter ->
                            val release = "$id-$chapter"
                            val key = "$id|en|?|${chapter + 1}"
                            chapters.bindString(1, release)
                            chapters.bindString(2, id)
                            chapters.bindString(3, """{"id":"$release","attributes":{"chapter":"${chapter + 1}","translatedLanguage":"en","pages":24},"relationships":[{"id":"$id","type":"manga"}]}""")
                            chapters.executeInsert()
                            index.bindString(1, release); index.bindString(2, id); index.bindString(3, key)
                            index.executeInsert()
                            progress.bindString(1, release); progress.bindString(2, id); progress.bindString(3, key)
                            progress.bindLong(4, if (chapter < 40) 23 else 2)
                            progress.bindLong(5, if (chapter < 40) 1 else 0)
                            progress.bindDouble(6, 0.0); progress.executeInsert()
                        }
                    }
                } finally { progress.close(); index.close(); chapters.close() }
            }
            val seededMs = (System.nanoTime() - seedStart) / 1e6
            device.executeShellCommand("dumpsys gfxinfo ${app.packageName} reset")
            val start = SystemClock.elapsedRealtime()
            activity = instrumentation.startActivitySync(Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
            instrumentation.runOnMainSync {
                vm = ViewModelProvider(activity!!)[ReaderViewModel::class.java]
                vm!!.currentTab.value = 0
                ViewModelProvider(activity!!)[UpdateViewModel::class.java].dismiss()
            }
            // Readiness timeouts are not frame/time budgets; emulator speed varies.
            assertTrue(device.wait(Until.hasObject(By.descStartsWith("Perf library ")), 20_000))
            val firstVisibleMs = SystemClock.elapsedRealtime() - start
            val visible = device.findObjects(By.descStartsWith("Perf library ")).size
            assertTrue("Library must stay lazy: visible=$visible", visible in 1..40)
            withTimeout(20_000) { vm!!.library.first { titles -> titles.count { it.id.startsWith(prefix) } == 1000 } }
            withTimeout(20_000) {
                val counts = app.dao.observeLibraryCounts("en").first { rows -> rows.any { it.mangaId == "$prefix-500" } }
                assertEquals(LibraryCount("$prefix-500", total = 50, unread = 10), counts.single { it.mangaId == "$prefix-500" })
            }
            assertTrue(vm!!.progress.value.isEmpty())
            val recompositionsBefore = Recomposer.runningRecomposers.value.sumOf { it.changeCount }
            val observationStart = System.nanoTime()
            repeat(50) { write -> app.dao.putProgress(Progress("$prefix-500-49", "$prefix-500", "$prefix-500|en|?|50", write % 23)) }
            assertEquals(50, app.dao.observeProgressForManga("$prefix-500").first().size)
            instrumentation.waitForIdleSync()
            assertTrue("An unselected Library must not retain all progress", vm!!.progress.value.isEmpty())
            val applies = Recomposer.runningRecomposers.value.sumOf { it.changeCount } - recompositionsBefore
            val observationMs = (System.nanoTime() - observationStart) / 1e6
            repeat(6) { device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4, device.displayWidth / 2, device.displayHeight / 3, 20) }
            device.waitForIdle()
            android.util.Log.i("KomoriBenchmark", "library titles=1000 indexed_chapters=50000 completed=40000 progress=50000 seed_ms=$seededMs first_activity_visible_ms=$firstVisibleMs visible_cover_nodes=$visible progress_writes=50 observation_ms=$observationMs composition_apply_delta=$applies pss_before_kb=$before pss_after_kb=${Debug.getPss()}")
            java.io.File(app.getExternalFilesDir(null), "large-library-gfx.txt").writeText(
                device.executeShellCommand("dumpsys gfxinfo ${app.packageName} framestats"),
            )
        } finally {
            instrumentation.runOnMainSync { vm?.viewModelScope?.cancel(); activity?.finish() }
            app.database.withTransaction {
                val sql = app.database.openHelper.writableDatabase
                sql.execSQL("DELETE FROM progress WHERE mangaId LIKE ?", arrayOf("$prefix%"))
                sql.execSQL("DELETE FROM chapter_index WHERE mangaId LIKE ?", arrayOf("$prefix%"))
                sql.execSQL("DELETE FROM chapters WHERE mangaId LIKE ?", arrayOf("$prefix%"))
                sql.execSQL("DELETE FROM shelf WHERE mangaId LIKE ?", arrayOf("$prefix%"))
                sql.execSQL("DELETE FROM manga WHERE id LIKE ?", arrayOf("$prefix%"))
            }
            app.settings.set("showContinue", settings.showContinue)
            app.settings.set("libraryAlphabetical", settings.libraryAlphabetical)
            app.settings.libraryView(settings.libraryStart, true)
            app.settings.libraryView(settings.lastLibraryView)
        }
    }
}
