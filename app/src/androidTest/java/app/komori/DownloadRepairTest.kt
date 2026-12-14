package app.komori

import android.graphics.Bitmap
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import app.komori.data.*
import app.komori.ui.ReaderViewModel
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DownloadRepairTest {
    @Test fun openPreservesStoppedIntentAndOnlyReclassifiesDamagedCompleteCopies() = runBlocking {
        inspectMatrix(open = true)
    }

    @Test fun scanPreservesStoppedIntentAndOnlyReclassifiesDamagedCompleteCopies() = runBlocking {
        inspectMatrix(open = false)
    }

    private suspend fun inspectMatrix(open: Boolean) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        app.startupRecovery?.join()
        val manager = WorkManager.getInstance(app)
        run {
            for (state in listOf("Paused", "Cancelled", "Failed", "Verification required", "Complete")) {
                for (health in listOf("healthy", "missing", "damaged")) {
                    val token = UUID.randomUUID().toString()
                    val source = if (state == "Verification required") "atsuadult" else "atsu"
                    val book = Manga(sourceId(source, "/manga/$token"), "Inspection fixture", "", "")
                    val id = sourceId(source, "/read/$token/chapter")
                    val chapter = Chapter(id, book.id, JSONObject().put("id", id)
                        .put("attributes", JSONObject().put("chapter", "1").put("translatedLanguage", "en").put("pages", 2))
                        .put("relationships", JSONArray().put(JSONObject().put("type", "manga").put("id", book.id))).toString())
                    val progress = Progress(id, book.id, chapter.release().key, 1, false, .4f)
                    val row = Download(id, book.id, "Inspection fixture", 2, 2, state,
                        error = if (state == "Complete") "" else "Retain recovery reason for $state", queuePosition = 19)
                    val vm = if (open) withContext(Dispatchers.Main) { ReaderViewModel(app) } else null
                    try {
                        chapterDirectory(app, id).mkdirs()
                        writePage(app, id, 0)
                        val intact = pageFile(app, id, 0).readBytes()
                        if (health == "healthy") writePage(app, id, 1)
                        if (health == "damaged") pageFile(app, id, 1).writeText("not an image")
                        app.dao.putManga(book)
                        app.dao.putChapters(listOf(chapter))
                        app.dao.putProgress(progress)
                        app.dao.putDownload(row)
                        if (vm != null) {
                            withContext(Dispatchers.Main) { vm.readOffline(row, startReading = false) }
                            withTimeout(5000) { vm.chapterStatus.first { it == "Saved chapter list · Offline" } }
                        } else {
                            val report = DownloadMaintenance(app).scan(setOf(id)) { }
                            assertEquals(1, report.checked)
                            assertEquals(if (health == "healthy") 0 else 1, report.damaged)
                        }
                        val inspected = requireNotNull(app.dao.download(id))
                        val needsRepair = state == "Complete" && health != "healthy"
                        assertEquals("$state/$health via ${if (open) "open" else "scan"}",
                            if (needsRepair) "Needs repair" else state, inspected.state)
                        assertEquals(if (health == "healthy") 2 else 1, inspected.done)
                        if (!needsRepair) assertEquals(row.copy(done = inspected.done), inspected)
                        assertArrayEquals(intact, pageFile(app, id, 0).readBytes())
                        assertEquals(progress, app.dao.progress(id))
                        assertTrue(manager.getWorkInfosForUniqueWork("download-$id").get().isEmpty())
                        if (state == "Verification required") assertTrue(app.dao.hasAtsumaruDownloadWaitingForVerification())
                        if (open && health == "healthy" && state != "Complete") {
                            ChapterFiles.locked(id) { markPageForRepair(app, id, 1) }
                            assertEquals(row.copy(done = 1), app.dao.download(id))
                            assertTrue(repairMarker(app, id, 1).exists())
                            assertArrayEquals(intact, pageFile(app, id, 0).readBytes())
                            assertEquals(progress, app.dao.progress(id))
                            assertTrue(manager.getWorkInfosForUniqueWork("download-$id").get().isEmpty())
                        }
                    } finally {
                        if (vm != null) withContext(Dispatchers.Main) { vm.viewModelScope.cancel() }
                        chapterStorageRoot(app, id).deleteRecursively()
                        app.dao.removeDownload(id)
                        app.dao.resetProgress(book.id)
                        app.database.openHelper.writableDatabase.apply {
                            execSQL("DELETE FROM chapter_index WHERE mangaId = ?", arrayOf(book.id))
                            execSQL("DELETE FROM chapters WHERE mangaId = ?", arrayOf(book.id))
                            execSQL("DELETE FROM manga WHERE id = ?", arrayOf(book.id))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun failedRepairKeepsDurableStateAndOtherPagesThenCompletesAfterReplacement() = runBlocking {
        val app =
            InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
                as KomoriApp
        val id = "repair-test-${UUID.randomUUID()}"
        try {
            chapterDirectory(app, id).mkdirs()
            writePage(app, id, 0)
            writePage(app, id, 1)
            val retained = pageFile(app, id, 1).readBytes()
            app.dao.putDownload(Download(id, id, "Test", 2, 2, "Complete"))
            ChapterFiles.locked(id) { markPageForRepair(app, id, 0) }
            assertEquals("Needs repair", app.dao.download(id)!!.state)
            assertEquals(1, app.dao.download(id)!!.done)
            assertTrue(repairMarker(app, id, 0).exists())
            assertArrayEquals(retained, pageFile(app, id, 1).readBytes())
            // Re-read persisted files/row with no in-memory repair list.
            ChapterFiles.locked(id) { reconcileDownload(app, id) }
            assertEquals("Needs repair", app.dao.download(id)!!.state)
            writePage(app, id, 0)
            repairMarker(app, id, 0).delete()
            ChapterFiles.locked(id) { reconcileDownload(app, id) }
            assertEquals("Complete", app.dao.download(id)!!.state)
            assertEquals(2, app.dao.download(id)!!.done)
        } finally {
            chapterDirectory(app, id).deleteRecursively()
            app.dao.removeDownload(id)
        }
    }

    @Test fun cancellingAfterQuarantineStillCheckpointsRepairWithoutEnqueueing() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KomoriApp
        app.startupRecovery?.join()
        val id = "repair-cancel-${UUID.randomUUID()}"
        try {
            check(chapterDirectory(app, id).mkdirs())
            writePage(app, id, 0)
            writePage(app, id, 1)
            val quarantined = pageFile(app, id, 0).readBytes()
            val retained = pageFile(app, id, 1).readBytes()
            val row = Download(id, id, "Repair cancellation", 2, 2, "Complete", queuePosition = 23)
            val progress = Progress(id, id, "chapter-1", 1, false, .4f)
            app.dao.putDownload(row)
            app.dao.putProgress(progress)
            val repair = launch(Dispatchers.IO) {
                val caller = currentCoroutineContext().job
                ChapterFiles.locked(id) {
                    markPageForRepair(app, id, 0, afterQuarantine = { caller.cancel() })
                }
            }
            repair.join()
            assertTrue(repair.isCancelled)
            assertFalse(pageFile(app, id, 0).exists())
            assertArrayEquals(quarantined, repairMarker(app, id, 0).readBytes())
            assertArrayEquals(retained, pageFile(app, id, 1).readBytes())
            val inspected = requireNotNull(app.dao.download(id))
            assertEquals("Needs repair", inspected.state)
            assertEquals(1, inspected.done)
            assertEquals(row.queuePosition, inspected.queuePosition)
            assertEquals(progress, app.dao.progress(id))
            assertTrue(WorkManager.getInstance(app).getWorkInfosForUniqueWork("download-$id").get().isEmpty())
        } finally {
            chapterDirectory(app, id).deleteRecursively()
            app.dao.removeDownload(id)
            app.dao.resetProgress(id)
        }
    }

    @Test
    fun missingFileCannotRemainComplete() = runBlocking {
        val app =
            InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
                as KomoriApp
        val id = "missing-test-${UUID.randomUUID()}"
        try {
            chapterDirectory(app, id).mkdirs()
            writePage(app, id, 0)
            app.dao.putDownload(Download(id, id, "Test", 2, 2, "Complete"))
            ChapterFiles.locked(id) { reconcileDownload(app, id) }
            assertEquals("Needs repair", app.dao.download(id)!!.state)
            assertEquals(1, app.dao.download(id)!!.done)
        } finally {
            chapterDirectory(app, id).deleteRecursively()
            app.dao.removeDownload(id)
        }
    }

    private fun writePage(app: KomoriApp, id: String, page: Int) {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        pageFile(app, id, page).outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }
}
